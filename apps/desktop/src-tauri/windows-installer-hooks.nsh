; Windows keeps drawing the icon it cached for a program path, even after the program changed.
; Ask it to read the icon of the program and its shortcuts again after every install.
!macro NSIS_HOOK_POSTINSTALL
  ; SHCNE_UPDATEITEM (0x2000) with SHCNF_PATHW (0x5) for each file that shows the icon
  System::Call 'shell32::SHChangeNotify(i 0x2000, i 0x5, w "$INSTDIR\${MAINBINARYNAME}.exe", p 0)'
  System::Call 'shell32::SHChangeNotify(i 0x2000, i 0x5, w "$SMPROGRAMS\${PRODUCTNAME}.lnk", p 0)'
  System::Call 'shell32::SHChangeNotify(i 0x2000, i 0x5, w "$DESKTOP\${PRODUCTNAME}.lnk", p 0)'
  ; SHCNE_ASSOCCHANGED (0x08000000) with SHCNF_FLUSH (0x1000)
  System::Call 'shell32::SHChangeNotify(i 0x08000000, i 0x1000, p 0, p 0)'
!macroend
