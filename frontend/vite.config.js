import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

/**
 * Link previews need absolute URLs. VITE_SITE_URL wins; on Netlify, URL (the site's main address) is set
 * automatically during the build. Locally it falls back to the dev address.
 */
function siteUrl() {
  const url = (process.env.VITE_SITE_URL || process.env.URL || 'http://localhost:5173').replace(/\/$/, '');
  return {
    name: 'site-url',
    transformIndexHtml: (html) => html.replaceAll('%SITE_URL%', url),
  };
}

export default defineConfig({
  plugins: [react(), siteUrl()],
  server: { port: 5173 },
});
