import React from "react";
import ReactDOM from "react-dom/client";
import "./styles/nexsend.css";
import { NexSendDesktopApp } from "./App";
import { AppErrorBoundary } from "./components/ErrorBoundary";

ReactDOM.createRoot(document.getElementById("root") as HTMLElement).render(
  <React.StrictMode>
    <AppErrorBoundary>
      <NexSendDesktopApp />
    </AppErrorBoundary>
  </React.StrictMode>
);
