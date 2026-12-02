# Syna website

Static landing site for `https://syna.software`. No build step: deploy this
directory as-is. The site has no analytics, cookies, or third-party embeds.

## Files

- `index.html` — landing page, features, download links
- `licensing.html` — commercial licensing page and requirements
- `privacy.html` — website privacy notes
- `styles.css` — shared responsive styling and the animation/light layer
- `main.js` — mobile menu, header state, scroll reveal, and pointer light; honors `prefers-reduced-motion`
- Button/CTA light is CSS-only: a repeated rainbow layer moved by `transform` (90° gradient, so the tile edges match) + a vertical waterfall sheen
- Hero contains only the large brand mark; `assets/syna-mark.png` is used as a mask over a **linear** rainbow layer, so the shape stays static while color flows horizontally. No conic/radial rainbow.
- The header/footer brand mark and favicon are monochrome gray-white; only the hero mark is rainbow.
- The mobile layout is intentionally compact: centered brand, smaller hero mark, a two-column fact strip, and horizontal platform rows.
- `assets/fonts/` — self-hosted Instrument Serif and Instrument Sans (SIL OFL 1.1; see `assets/fonts/OFL.txt`). No external font requests.
- `assets/syna-logo.png` — framed transparent logo used for the social preview
- `assets/syna-icon.png`, `assets/apple-touch-icon.png` — monochrome mark icons on a dark rounded tile (header/footer/tab branding stays gray-white)
- `assets/syna-mark.png` — green transparent mark used as a CSS mask for the animated rainbow hero icon (copy from `../SynaLogo.png` after changing the source artwork)
- All looping animations are closed loops: gradient tiles translate by exactly one tile width, and sheen/packet layers are invisible at both ends. Avoid `background-position` loops with mismatched edge colors.
- `CNAME` — GitHub Pages custom domain (`syna.software`)
- `_headers` — Cloudflare Pages security headers/CSP
- `404.html`, `robots.txt`, `sitemap.xml` — basic static-site behavior

The GitHub links currently point at `https://github.com/Verlintas/Syna`. Update
them if the repository name changes.

## Hosting

### Current deployment (2026-12-02)

Cloudflare Workers static assets is serving the site from the `syna-software`
worker, with the custom domain `syna.software`. The deployment was created by
uploading `syna-site.zip` through the Cloudflare dashboard. The worker URL is
`syna-software.ulv777777.workers.dev`; the public URL is
`https://syna.software`.

Cloudflare Email Routing is enabled: `licensing@syna.software` forwards to the
account owner's Gmail. `syna.software` has Cloudflare MX/SPF records. No paid
mailbox or API token is required for this inbound path.

### Fastest path: Cloudflare Pages/Workers direct upload (no GitHub repo needed)

1. Cloudflare dashboard → **Workers & Pages** → **Create** → **Pages** →
   **Upload assets**.
2. Name: `syna-software` (the current deployment is a Worker with static assets).
3. Upload `syna-site.zip` or the contents of this `site/` directory, then deploy.
4. Open the project → **Custom domains** → add `syna.software`.
   Cloudflare creates the needed apex DNS record automatically.
5. Add `www.syna.software` as another custom domain and redirect it to the apex.
6. The `_headers` file supplies the CSP/security headers; `404.html` is the
   not-found page.

This path does not require a GitHub repository or a build command. When the
repository is public, switch the Pages project to Git integration if desired.

### GitHub Pages / git integration

Cloudflare Pages can also build from the repository:

1. Put `syna.software` on Cloudflare DNS.
2. Create a Pages project from the GitHub repository.
3. Set the build output directory to `site` with no build command.
4. Add `syna.software` as the custom domain; redirect `www` to the apex.
5. Add a redirect rule so `https://syna.verlintas.dev/*` 301s to
   `https://syna.software/*` (or use a small Cloudflare Worker). This is optional;
   a plain link from `verlintas.dev` also works.

GitHub Pages works too: publish the `site/` directory, add a `CNAME` containing
`syna.software`, and point DNS at GitHub Pages. GitHub Pages does not provide
email routing; use Cloudflare DNS for that even if the site is on GitHub Pages.

## Email: `licensing@syna.software`

The site only needs a contact address, not a full mail server. Start with
Cloudflare Email Routing:

1. Your `syna.software` zone is already active in Cloudflare; no registrar
   change is needed if the status is active.
2. Open **Email → Email Routing** and enable it.
3. Add your existing mailbox as a destination and verify the verification email.
4. Create a custom address: `licensing@syna.software` → your verified mailbox.
5. Send a test from an unrelated mailbox; check spam and reply-to behavior.
6. Add `security@syna.software` as a second alias if you want vulnerability
   reports by email; update `SECURITY.md` before publishing the alias.

This is **inbound forwarding only** and costs nothing. Replies come from your
Gmail/personal mailbox unless you add a real mailbox or outbound identity. For a
free/low-cost `licensing@syna.software` mailbox that can send and receive, check
whether Zoho Mail's free plan is still available for your account; otherwise use
one of:

- **Zoho Mail** — low-cost custom-domain mailbox, good international coverage;
- **Fastmail** — paid, reliable, privacy-friendly;
- **Proton Mail** — paid, privacy-focused; check access from mainland China;
- **Google Workspace** — paid; check access from mainland China;
- **Aliyun/Tencent Enterprise Mail** — convenient in mainland China, but verify
  international deliverability and real-name requirements.

When you add a sending mailbox, configure SPF, DKIM, and DMARC for
`syna.software` before publishing the address.

## Contact form later

The current licensing page uses a `mailto:` link so there is no backend or
third-party form processor. If a form is added later, use a Cloudflare Pages
Function/Worker or a privacy-reviewed form provider, add rate limiting and a
honeypot, and update `privacy.html` before launch. Do not put a personal email
address directly in the HTML.

## Checks

- Keep all links relative or pointing at the current GitHub repository.
- Do not add third-party fonts, scripts, analytics, or tracking pixels. Fonts are self-hosted under `assets/fonts/`.
- Keep the v1 Community warning visible: unaudited, self-signed Android, unsigned macOS, no recovery.
- If the hero mark artwork changes, copy `../SynaLogo.png` to `assets/syna-mark.png` and keep the mask-based rendering (no static rainbow image).
