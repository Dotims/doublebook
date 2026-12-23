import react from "@vitejs/plugin-react";
import { defineConfig } from "vitest/config";

const edge = process.env.DOUBLEBOOK_EDGE ?? "http://localhost:18080";

export default defineConfig({
  plugins: [react()],
  server: { port: 18000, strictPort: true, proxy: { "/api": edge } },
  build: { target: "es2024" },
  test: { environment: "node", include: ["src/**/*.test.ts"] },
});
