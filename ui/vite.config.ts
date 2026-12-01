import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

// In dev the API runs on :8080 (Spring Boot); `npm run build` emits into the server's static resources
// so the single Spring Boot jar serves the UI.
export default defineConfig({
  plugins: [react()],
  server: { port: 5173, proxy: { '/api': 'http://localhost:8080' } },
  build: { outDir: '../server/src/main/resources/static', emptyOutDir: true },
})
