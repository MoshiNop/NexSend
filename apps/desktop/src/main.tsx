import React from "react";
import ReactDOM from "react-dom/client";
import "./styles/nexsend.css";
import { NexSendDesktopApp } from "./App";

ReactDOM.createRoot(document.getElementById("root") as HTMLElement).render(
  <React.StrictMode>
    <NexSendDesktopApp />
  </React.StrictMode>
);
