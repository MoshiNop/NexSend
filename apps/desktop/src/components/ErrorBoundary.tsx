import React from "react";
import { resolveDesktopTheme } from "../theme";

interface ErrorBoundaryProps {
  children: React.ReactNode;
}

interface ErrorBoundaryState {
  error: Error | null;
}

/**
 * Last line of defence for the desktop window: a render error anywhere in the tree would
 * otherwise unmount everything and leave a blank window with no way to recover. The Rust
 * core keeps running in the backend, so reloading the view loses no transfer state.
 */
export class AppErrorBoundary extends React.Component<ErrorBoundaryProps, ErrorBoundaryState> {
  state: ErrorBoundaryState = { error: null };

  static getDerivedStateFromError(error: Error): ErrorBoundaryState {
    return { error };
  }

  componentDidCatch(error: Error, info: React.ErrorInfo): void {
    console.error("NexSend UI crashed", error, info.componentStack);
  }

  render(): React.ReactNode {
    const { error } = this.state;
    if (!error) {
      return this.props.children;
    }
    const theme = resolveDesktopTheme("System");
    return (
      <div
        role="alert"
        style={{
          minHeight: "100vh",
          display: "flex",
          flexDirection: "column",
          alignItems: "center",
          justifyContent: "center",
          gap: 14,
          padding: 32,
          background: theme.bgPage,
          color: theme.textPrimary,
          fontFamily: "var(--ns-font)",
          textAlign: "center",
        }}
      >
        <h1 style={{ margin: 0, fontSize: 26, fontWeight: 800, letterSpacing: -0.6 }}>NexSend hit a display problem</h1>
        <p style={{ margin: 0, maxWidth: 460, color: theme.textMuted, fontWeight: 500, lineHeight: 1.5 }}>
          Transfers keep running in the background. Reload the window to continue.
        </p>
        <p style={{ margin: 0, maxWidth: 460, color: theme.textMuted, fontSize: 12.5, wordBreak: "break-word" }}>
          {error.message}
        </p>
        <button
          className="ns-pressable"
          onClick={() => window.location.reload()}
          style={{
            border: "none",
            borderRadius: 999,
            minHeight: 44,
            padding: "0 26px",
            fontFamily: "inherit",
            fontSize: 14,
            fontWeight: 700,
            cursor: "pointer",
            background: theme.accentSolid,
            color: theme.onAccent,
          }}
        >
          Reload
        </button>
      </div>
    );
  }
}
