//! Whether Windows Firewall lets other devices reach NexSend, and the rule that allows it.
//!
//! The rules are read from the registry, which needs no administrator rights and, unlike the output
//! of `netsh`, does not depend on the language of Windows.

use std::collections::BTreeMap;

pub const RULE_NAME: &str = "NexSend Local Sharing";

const TCP: &str = "6";
const UDP: &str = "17";

/// What the firewall does with incoming connections on one kind of network.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NetworkProfile {
    /// `Public`, `Private` or `Domain`, as the rules spell it.
    pub name: &'static str,
    /// False when the firewall is off or lets everything in.
    pub filters_incoming: bool,
}

struct Rule {
    fields: BTreeMap<String, Vec<String>>,
}

impl Rule {
    /// Parses `v2.10|Action=Allow|Active=TRUE|Dir=In|Protocol=6|Profile=Public|App=C:\...|`.
    fn parse(raw: &str) -> Self {
        let mut fields = BTreeMap::<String, Vec<String>>::new();
        for (key, value) in raw.split('|').filter_map(|part| part.split_once('=')) {
            fields.entry(key.to_string()).or_default().push(value.to_string());
        }
        Self { fields }
    }

    fn has(&self, key: &str, wanted: &str) -> bool {
        self.fields
            .get(key)
            .is_some_and(|values| values.iter().any(|v| v.eq_ignore_ascii_case(wanted)))
    }

    /// A missing field stands for "any".
    fn is_any_or(&self, key: &str, wanted: &str) -> bool {
        !self.fields.contains_key(key) || self.has(key, wanted)
    }

    fn covers_port(&self, port: u16) -> bool {
        let mut limited = false;
        for value in ["LPort", "LPort2_10"].iter().filter_map(|k| self.fields.get(*k)).flatten() {
            limited = true;
            let (low, high) = value.split_once('-').unwrap_or((value, value));
            if low.parse().is_ok_and(|low: u16| low <= port)
                && high.parse().is_ok_and(|high: u16| port <= high)
            {
                return true;
            }
        }
        !limited
    }

    fn applies(&self, action: &str, profile: &str, protocol: &str, port: u16) -> bool {
        self.has("Action", action)
            && self.has("Active", "TRUE")
            && self.has("Dir", "In")
            && self.is_any_or("Profile", profile)
            && self.is_any_or("Protocol", protocol)
            && self.covers_port(port)
    }
}

/// Whether other devices are kept out on one of the `connected` networks.
pub fn is_blocked(
    rules: &[String],
    exe: &str,
    connected: &[NetworkProfile],
    discovery_port: u16,
    transfer_port: u16,
) -> bool {
    let rules: Vec<Rule> = rules.iter().map(|raw| Rule::parse(raw)).collect();
    connected.iter().filter(|profile| profile.filters_incoming).any(|profile| {
        [(UDP, discovery_port), (TCP, transfer_port)].iter().any(|&(protocol, port)| {
            let matching = |action: &str| {
                rules.iter().any(|rule| {
                    // A rule for a Windows service or a store app says nothing about this program.
                    let for_us = match rule.fields.get("App") {
                        Some(_) => rule.has("App", exe),
                        None => {
                            rule.fields.contains_key("LPort")
                                && !["Svc", "AppPkgId", "LUAuth"]
                                    .iter()
                                    .any(|k| rule.fields.contains_key(*k))
                        }
                    };
                    for_us && rule.applies(action, profile.name, protocol, port)
                })
            };
            // A block rule always wins over an allow rule.
            matching("Block") || !matching("Allow")
        })
    })
}

/// Whether a rule keeps `exe` out by name. Windows adds one when its own question is dismissed.
pub fn has_block_rule(rules: &[String], exe: &str) -> bool {
    rules.iter().map(|raw| Rule::parse(raw)).any(|rule| {
        rule.has("App", exe) && rule.has("Action", "Block") && rule.has("Dir", "In")
    })
}

/// The commands that let other devices in, for an administrator.
///
/// On public networks only devices on the same subnet may connect.
pub fn allow_commands(netsh: &str, exe: &str, replace_block_rules: bool) -> String {
    let add = format!(
        "{netsh} advfirewall firewall add rule name=\"{RULE_NAME}\" dir=in action=allow program=\"{exe}\" enable=yes"
    );
    let remove = |name: &str| {
        format!("{netsh} advfirewall firewall delete rule name={name} dir=in program=\"{exe}\"")
    };
    let mut commands = vec![if replace_block_rules {
        remove("all")
    } else {
        remove(&format!("\"{RULE_NAME}\""))
    }];
    commands.push(format!("{add} profile=private,domain"));
    commands.push(format!("{add} profile=public remoteip=localsubnet"));
    commands.join(" & ")
}

#[cfg(windows)]
mod system {
    use super::*;
    use std::os::windows::ffi::{OsStrExt, OsStringExt};
    use std::os::windows::process::CommandExt;
    use windows_sys::Win32::System::Registry::{
        RegCloseKey, RegEnumValueW, RegOpenKeyExW, RegQueryValueExW, HKEY, HKEY_LOCAL_MACHINE,
        KEY_READ, REG_DWORD, REG_SZ,
    };

    const POLICY: &str =
        r"SYSTEM\CurrentControlSet\Services\SharedAccess\Parameters\FirewallPolicy";
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    const ERROR_NO_MORE_ITEMS: u32 = 259;

    fn wide(text: &str) -> Vec<u16> {
        std::ffi::OsStr::new(text).encode_wide().chain(std::iter::once(0)).collect()
    }

    struct Key(HKEY);

    impl Key {
        fn open(path: &str) -> Option<Self> {
            let mut key: HKEY = std::ptr::null_mut();
            let status = unsafe {
                RegOpenKeyExW(HKEY_LOCAL_MACHINE, wide(path).as_ptr(), 0, KEY_READ, &mut key)
            };
            (status == 0 && !key.is_null()).then_some(Self(key))
        }

        fn dword(&self, name: &str) -> Option<u32> {
            let (mut kind, mut value, mut len) = (0u32, 0u32, 4u32);
            let status = unsafe {
                RegQueryValueExW(
                    self.0,
                    wide(name).as_ptr(),
                    std::ptr::null(),
                    &mut kind,
                    (&mut value as *mut u32).cast(),
                    &mut len,
                )
            };
            (status == 0 && kind == REG_DWORD).then_some(value)
        }

        fn strings(&self) -> Vec<String> {
            let mut out = Vec::new();
            let mut name = vec![0u16; 16_384];
            let mut data = vec![0u16; 32_768];
            for index in 0.. {
                let mut name_len = name.len() as u32;
                let mut data_len = (data.len() * 2) as u32;
                let mut kind = 0u32;
                let status = unsafe {
                    RegEnumValueW(
                        self.0,
                        index,
                        name.as_mut_ptr(),
                        &mut name_len,
                        std::ptr::null(),
                        &mut kind,
                        data.as_mut_ptr().cast(),
                        &mut data_len,
                    )
                };
                match status {
                    0 if kind == REG_SZ => {
                        let text = &data[..(data_len as usize / 2).min(data.len())];
                        out.push(String::from_utf16_lossy(text).trim_end_matches('\0').to_string());
                    }
                    ERROR_NO_MORE_ITEMS => break,
                    // An unreadable value is skipped; the limit ends the loop on a broken key.
                    _ if index > 20_000 => break,
                    _ => {}
                }
            }
            out
        }
    }

    impl Drop for Key {
        fn drop(&mut self) {
            unsafe {
                RegCloseKey(self.0);
            }
        }
    }

    pub fn rules() -> Vec<String> {
        Key::open(&format!(r"{POLICY}\FirewallRules")).map(|key| key.strings()).unwrap_or_default()
    }

    fn profile(name: &'static str) -> NetworkProfile {
        // The key of the private profile has kept its name from Windows XP.
        let key = if name == "Private" { "Standard" } else { name };
        let key = Key::open(&format!(r"{POLICY}\{key}Profile"));
        let value = |name| key.as_ref().and_then(|key| key.dword(name));
        NetworkProfile {
            name,
            filters_incoming: value("EnableFirewall") != Some(0)
                && value("DefaultInboundAction") != Some(0),
        }
    }

    fn system_dir() -> Option<String> {
        #[link(name = "kernel32")]
        extern "system" {
            fn GetSystemDirectoryW(buffer: *mut u16, size: u32) -> u32;
        }
        let mut buf = [0u16; 260];
        let len = unsafe { GetSystemDirectoryW(buf.as_mut_ptr(), buf.len() as u32) } as usize;
        (len > 0 && len < buf.len())
            .then(|| std::ffi::OsString::from_wide(&buf[..len]).to_string_lossy().into_owned())
    }

    /// The kinds of network this computer is connected to right now.
    pub fn connected_profiles() -> Vec<NetworkProfile> {
        let Some(dir) = system_dir() else {
            return Vec::new();
        };
        let output = std::process::Command::new(format!(
            r"{dir}\WindowsPowerShell\v1.0\powershell.exe"
        ))
        .args([
            "-NoProfile",
            "-NonInteractive",
            "-Command",
            "Get-NetConnectionProfile | ForEach-Object { [int]$_.NetworkCategory }",
        ])
        .creation_flags(CREATE_NO_WINDOW)
        .output();
        let Ok(output) = output else {
            return Vec::new();
        };
        let mut names: Vec<&'static str> = String::from_utf8_lossy(&output.stdout)
            .split_whitespace()
            .filter_map(|category| match category {
                "0" => Some("Public"),
                "1" => Some("Private"),
                "2" => Some("Domain"),
                _ => None,
            })
            .collect();
        names.sort_unstable();
        names.dedup();
        names.into_iter().map(profile).collect()
    }

    pub fn exe_path() -> Option<String> {
        let path = std::env::current_exe().ok()?.display().to_string();
        Some(path.trim_start_matches(r"\\?\").to_string())
    }

    /// Asks Windows for administrator rights and adds the rule. Returns once the user has answered.
    pub fn request_allow(exe: &str) -> Result<(), String> {
        use windows_sys::Win32::UI::Shell::ShellExecuteW;
        const DECLINED: isize = 5;

        // `cmd` replaces %NAME% even inside quotes, so such a path could turn into another command.
        if exe.contains(['%', '"']) {
            return Err("The path of NexSend contains a % sign. Copy the command from Ports and firewall and run it as administrator.".to_string());
        }
        let dir = system_dir().ok_or("The Windows folder was not found.")?;
        let netsh = format!("\"{dir}\\netsh.exe\"");
        let commands = allow_commands(&netsh, exe, has_block_rule(&rules(), exe));
        let answer = unsafe {
            ShellExecuteW(
                std::ptr::null_mut(),
                wide("runas").as_ptr(),
                wide(&format!(r"{dir}\cmd.exe")).as_ptr(),
                wide(&format!("/d /s /c \"{commands}\"")).as_ptr(),
                wide(&dir).as_ptr(),
                0, // SW_HIDE
            )
        } as isize;
        match answer {
            DECLINED => Err("Nothing was changed: Windows did not get your permission.".to_string()),
            ..=32 => Err("Windows could not open the permission window.".to_string()),
            _ => Ok(()),
        }
    }
}

/// Whether the firewall keeps other devices out right now. Takes about a second on Windows, so not
/// for the UI thread. Always false on other systems, which have their own check.
#[cfg(windows)]
pub fn blocks_other_devices(discovery_port: u16, transfer_port: u16) -> bool {
    let Some(exe) = system::exe_path() else {
        return false;
    };
    let connected = system::connected_profiles();
    is_blocked(&system::rules(), &exe, &connected, discovery_port, transfer_port)
}

#[cfg(not(windows))]
pub fn blocks_other_devices(_discovery_port: u16, _transfer_port: u16) -> bool {
    false
}

/// Lets the user allow NexSend in the firewall, then waits until the rule works.
#[cfg(windows)]
pub fn allow_other_devices(discovery_port: u16, transfer_port: u16) -> Result<(), String> {
    let exe = system::exe_path().ok_or("The path of NexSend was not found.")?;
    system::request_allow(&exe)?;
    let connected = system::connected_profiles();
    for _ in 0..20 {
        if !is_blocked(&system::rules(), &exe, &connected, discovery_port, transfer_port) {
            return Ok(());
        }
        std::thread::sleep(std::time::Duration::from_millis(250));
    }
    Err("The firewall still blocks NexSend. A security program or your organization may manage it.".to_string())
}

#[cfg(not(windows))]
pub fn allow_other_devices(_discovery_port: u16, _transfer_port: u16) -> Result<(), String> {
    Err("Use the command shown under Ports and firewall.".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    const EXE: &str = r"C:\Users\Anna\AppData\Local\NexSend\nexsend-desktop.exe";

    fn blocked_on(rules: &[String], name: &'static str) -> bool {
        let connected = [NetworkProfile { name, filters_incoming: true }];
        is_blocked(rules, EXE, &connected, 53318, 53319)
    }

    fn rule(action: &str, protocol: &str, rest: &str) -> String {
        format!("v2.10|Action={action}|Active=TRUE|Dir=In|Protocol={protocol}|{rest}|Name=NexSend|")
    }

    #[test]
    fn a_rule_counts_only_for_its_program_network_and_protocol() {
        let app = format!("Profile=Public|App={}", EXE.to_uppercase());
        let both = [rule("Allow", "17", &app), rule("Allow", "6", &app)];
        assert!(!blocked_on(&both, "Public"));
        assert!(blocked_on(&both, "Private"), "allowed on public networks only");
        assert!(blocked_on(&both[..1], "Public"), "files need TCP");
        assert!(blocked_on(&[], "Public"), "no rule at all");
        let other = [rule("Allow", "17", r"App=C:\other.exe"), rule("Allow", "6", r"App=C:\other.exe")];
        assert!(blocked_on(&other, "Public"));
        let off = [NetworkProfile { name: "Public", filters_incoming: false }];
        assert!(!is_blocked(&[], EXE, &off, 53318, 53319), "the firewall is off");
        assert!(!is_blocked(&[], EXE, &[], 53318, 53319), "not connected");
    }

    #[test]
    fn a_dismissed_windows_question_wins_over_an_allow_rule() {
        let app = format!("App={EXE}");
        let mut rules = vec![rule("Allow", "17", &app), rule("Allow", "6", &app)];
        assert!(!blocked_on(&rules, "Private"));
        assert!(!has_block_rule(&rules, EXE));
        rules.push(rule("Block", "6", &format!("Profile=Private|{app}")));
        assert!(blocked_on(&rules, "Private"));
        assert!(has_block_rule(&rules, EXE));
        rules[2] = rules[2].replace("Active=TRUE", "Active=FALSE");
        assert!(!blocked_on(&rules, "Private"));
    }

    #[test]
    fn rules_for_the_ports_count_too() {
        let ports = [
            rule("Allow", "17", "Profile=Private|LPort=53317|LPort=53318"),
            rule("Allow", "6", "Profile=Private|LPort2_10=53318-53320|LPort=80"),
        ];
        assert!(!blocked_on(&ports, "Private"));
        let service = ports.clone().map(|r| format!("{r}Svc=dnscache|"));
        assert!(blocked_on(&service, "Private"));
    }

    #[test]
    fn public_networks_are_opened_to_the_same_subnet_only() {
        let text = allow_commands("netsh", EXE, false);
        assert!(text.contains("profile=public remoteip=localsubnet"));
        assert!(text.contains("profile=private,domain"));
        assert!(!text.contains("name=all"));
        assert!(allow_commands("netsh", EXE, true).contains("delete rule name=all dir=in program="));
    }

    /// Reads the real rules of this computer; changes nothing.
    #[cfg(windows)]
    #[test]
    fn the_rules_of_windows_can_be_read() {
        let rules = system::rules();
        assert!(rules.iter().any(|r| r.contains("|Action=Allow|") && r.contains("|Dir=In|")));
        let connected = system::connected_profiles();
        println!("{} rules, connected to {connected:?}", rules.len());
    }
}
