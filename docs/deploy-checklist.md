# Going live: the steps only you can do

Everything in the repo is ready (`render.yaml`, `frontend/netlify.toml`, the Docker image, the uptime check).
These steps need your own accounts. Secrets go only into the dashboards named below, never into chat or git.

1. **Push to GitHub.** Make sure `.env` files are not committed (`git status` should not list any).
2. **Neon (optional, keeps saved scans across restarts).** Create a free project, copy the connection string
   (`postgresql://...`). You'll paste it into Render as `DATABASE_URL`.
3. **GitHub token (recommended).** github.com → Settings → Developer settings → Fine-grained tokens → new token,
   *Public repositories (read-only)*, no permissions. This raises GitHub's limit from 60 to 5,000 downloads an hour.
4. **Render.** New → Blueprint → pick the repo. It reads `render.yaml`. When asked, paste:
   `GITHUB_TOKEN`, `DATABASE_URL` (optional), `GEMINI_API_KEY` (optional), and leave `ALLOWED_ORIGINS` for step 6.
   Wait for the deploy, then open `https://<service>.onrender.com/actuator/health`: it should say `UP`.
5. **Netlify.** Add new site → Import from GitHub → base directory `frontend`. Under Environment variables add
   `VITE_API_URL` = your Render URL. Deploy. (Netlify sets `URL` itself, which the link-preview tags use.)
6. **Connect them.** In Render, set `ALLOWED_ORIGINS` to your Netlify URL (and your domain, comma-separated, once
   you have it). Render redeploys.
7. **Custom domain (optional).** Netlify → Domain management → Add a domain, then follow its DNS steps. Add the
   domain to Render's `ALLOWED_ORIGINS`. If you set `VITE_SITE_URL` to the domain in Netlify, previews use it too.
8. **Uptime check.** GitHub → repo Settings → Secrets and variables → Actions → *Variables*: add `API_URL`
   (Render URL) and `SITE_URL` (site URL). The *Uptime* workflow then runs every 10 minutes, keeps the server
   awake, and GitHub emails you when a check fails.
9. **Check the link preview.** Paste your site URL into https://www.linkedin.com/post-inspector/ and into a
   WhatsApp chat: you should see the title, the one-line description and the map picture.
10. **Error logs.** Render → your service → Logs. Unexpected failures are logged with `Unexpected error` and the
    stack trace; GitHub and rate-limit problems are logged as warnings.

Then run `python3 scripts/check_real_repos.py https://<service>.onrender.com` to scan the 20 test repos on the
live server.
