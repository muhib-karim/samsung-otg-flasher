#!/usr/bin/env node
/**
 * Zero-dependency static preview server for ephemeral CI runs of apps/web-flasher/dist.
 */
import http from "node:http";
import fs from "node:fs";
import path from "node:path";

const MIME = {
  ".html": "text/html; charset=utf-8",
  ".js": "application/javascript; charset=utf-8",
  ".mjs": "application/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".webmanifest": "application/manifest+json; charset=utf-8",
  ".png": "image/png",
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".svg": "image/svg+xml",
  ".ico": "image/x-icon",
  ".map": "application/json; charset=utf-8",
};

export function startDistServer(distDir, port = 4173) {
  const root = path.resolve(distDir);
  if (!fs.existsSync(path.join(root, "index.html"))) {
    throw new Error(`Built web dist not found at ${root}/index.html`);
  }

  const server = http.createServer((req, res) => {
    const rawUrl = (req.url || "/").split("?")[0];
    const safeRel = path.normalize(decodeURIComponent(rawUrl)).replace(/^(\.\.(\/|\\|$))+/, "");
    let target = path.join(root, safeRel === "/" || safeRel === "" ? "index.html" : safeRel);
    if (fs.existsSync(target) && fs.statSync(target).isDirectory()) {
      target = path.join(target, "index.html");
    }
    if (!fs.existsSync(target)) {
      res.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" });
      res.end("Not Found");
      return;
    }
    const ext = path.extname(target).toLowerCase();
    res.writeHead(200, {
      "Content-Type": MIME[ext] || "application/octet-stream",
      "Cache-Control": "no-store",
    });
    fs.createReadStream(target).pipe(res);
  });

  return new Promise((resolve, reject) => {
    server.on("error", reject);
    server.listen(port, "127.0.0.1", () => {
      const addr = server.address();
      const actualPort = typeof addr === "object" && addr ? addr.port : port;
      resolve({
        url: `http://127.0.0.1:${actualPort}/`,
        close: () => new Promise((r) => server.close(() => r())),
      });
    });
  });
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const distDir = process.argv[2] || path.resolve(process.cwd(), "../../apps/web-flasher/dist");
  const port = Number(process.argv[3] || process.env.PREVIEW_PORT || 4173);
  const srv = await startDistServer(distDir, port);
  console.log(`PREVIEW_SERVER_READY ${srv.url}`);
  process.on("SIGTERM", () => srv.close().then(() => process.exit(0)));
  process.on("SIGINT", () => srv.close().then(() => process.exit(0)));
}
