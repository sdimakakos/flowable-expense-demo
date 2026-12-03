import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// The Spring Boot app (port 8080) serves the API and the login page.
const backend = 'http://localhost:8080';
const apiPaths = ['/me', '/expenses', '/expense-types', '/tasks', '/forms', '/models', '/login', '/logout'];

export default defineConfig({
  plugins: [react()],
  build: {
    // Maven runs this build (frontend-maven-plugin in pom.xml) and copies dist/ to target/classes/static,
    // where Spring Boot serves it
    outDir: 'dist',
    emptyOutDir: true,
    chunkSizeWarningLimit: 4000,   // Form.io and bpmn-js are large; they load once and are cached
  },
  server: {
    // npm run dev (or .\run.ps1 ui): hot reload on http://localhost:5173, API calls go to the running app.
    // Same host name, so the session cookie of the app is sent along.
    port: 5173,
    proxy: Object.fromEntries(apiPaths.map(p => [p, { target: backend }])),
  },
});
