import { ImageResponse } from "next/og";

export const size = { width: 1200, height: 630 };
export const contentType = "image/png";

export default function OpenGraphImage() {
  return new ImageResponse(
    <div style={{
      display: "flex", flexDirection: "column", justifyContent: "center",
      width: "100%", height: "100%", padding: 90,
      color: "#f5f5f5", background: "#171717",
      backgroundImage: "linear-gradient(135deg, #171717, #303846)",
    }}>
      <div style={{ fontSize: 106, fontWeight: 700 }}>Dialo</div>
      <div style={{ fontSize: 44, marginTop: 20 }}>Android assistant and SIM dialer</div>
    </div>,
    size,
  );
}
