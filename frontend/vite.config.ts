import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'

// One .env for the whole project: Vite reads the repository root's .env, and only
// variables prefixed VITE_ (e.g. VITE_API_BASE_URL) ever reach browser code.
export default defineConfig({
  plugins: [react(), tailwindcss()],
  envDir: '..',
  server: { port: 5173, strictPort: true },
  preview: { port: 5173, strictPort: true },
})
