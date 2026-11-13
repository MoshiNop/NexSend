import React from "react";
import ReactDOM from "react-dom/client";
import { NexSendDesktopApp } from "./App";

ReactDOM.createRoot(document.getElementById("root") as HTMLElement).render(
  <React.StrictMode>
    <NexSendDesktopApp
      deviceName="NexSend Desktop"
      visibility="Everyone"
      timerRemainingSecs={null}
      nearbyDevices={[]}
      browserShare={{
        status: "Running",
        local_ip: "127.0.0.1",
        port: 53320,
        url: "https://127.0.0.1:53320",
        qr_payload: "https://127.0.0.1:53320/?code=100-200",
        short_access_code: "100-200",
        pin_code: null,
        require_upload_approval: true,
      }}
      qrSvgMarkup=""
      onDispatchCommand={() => {}}
    />
  </React.StrictMode>
);

