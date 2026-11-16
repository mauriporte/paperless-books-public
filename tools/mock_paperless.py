"""Fake Paperless-ngx API for testing Paperless Books without real credentials.
Token: 'test-token' (POST /api/token/ with reader / pw returns it).
With --cf, requests without the cookie CF_Authorization=<CF_OK> get Cloudflare Access's 302; /cdn-cgi/access/login is a fake email-code page that sets it."""
import json, sys, os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs
HERE = os.getcwd()  # serve book.pdf and thumb.png from the folder you run it in
CF = "--cf" in sys.argv
CF_OK = os.environ.get("CF_OK", "ok")  # change it to simulate an expired Cloudflare session
TAGS = [{"id": 7, "name": "Libros"}, {"id": 3, "name": "Facturas"}]
DOCS = [{"id": i, "title": f"Libro {i:03d}", "tags": [7]} for i in range(1, 131)] + \
       [{"id": 500 + i, "title": f"Factura {i}", "tags": [3]} for i in range(1, 6)]
class H(BaseHTTPRequestHandler):
    def send(self, code, body, ctype="application/json"):
        self.send_response(code); self.send_header("Content-Type", ctype); self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body)
    def do_GET(self):
        u = urlparse(self.path); q = {k: v[0] for k, v in parse_qs(u.query).items()}
        if u.path == "/cdn-cgi/access/login":
            return self.send(200, b'<html><body style="font-size:40px"><p>Cloudflare Access (mock)</p><p>Email code sent.</p><a id="go" href="/cdn-cgi/access/authorized">Sign in</a></body></html>', "text/html")
        if u.path == "/cdn-cgi/access/authorized":
            self.send_response(302); self.send_header("Set-Cookie", "CF_Authorization=" + CF_OK + "; Path=/"); self.send_header("Location", "/"); self.end_headers(); return
        if CF and "CF_Authorization=" + CF_OK + "" not in (self.headers.get("Cookie") or ""):
            self.send_response(302); self.send_header("Location", "/cdn-cgi/access/login?redirect_url=" + u.path); self.end_headers(); return
        if u.path == "/":
            return self.send(200, b"<html><body>Paperless (mock)</body></html>", "text/html")
        if u.path == "/opds":  # a one-book OPDS catalog serving book.pdf, to test "Send to Paperless"
            return self.send(200, b'<feed xmlns="http://www.w3.org/2005/Atom"><title>Mock OPDS</title><entry><title>Mock PDF Book</title>'
                b'<author><name>Mock</name></author><link rel="http://opds-spec.org/acquisition" type="application/pdf" href="/book.pdf"/></entry></feed>', "application/atom+xml")
        if u.path == "/book.pdf":
            return self.send(200, open(os.path.join(HERE, "book.pdf"), "rb").read(), "application/pdf")
        if self.headers.get("Authorization") != "Token test-token":
            return self.send(401, b'{"detail":"Invalid token."}')
        if u.path == "/api/tags/":
            r = [t for t in TAGS if "name__iexact" not in q or t["name"].lower() == q["name__iexact"].lower()]
            return self.send(200, json.dumps({"count": len(r), "next": None, "results": r}).encode())
        if u.path == "/api/documents/":
            r = DOCS
            if "tags__id__all" in q: r = [d for d in r if int(q["tags__id__all"]) in d["tags"]]
            if "title_content" in q: r = [d for d in r if q["title_content"].lower() in d["title"].lower()]
            size, page = int(q.get("page_size", 25)), int(q.get("page", 1))
            chunk = r[(page - 1) * size: page * size]
            nxt = "http://wrong-scheme/next" if page * size < len(r) else None
            return self.send(200, json.dumps({"count": len(r), "next": nxt, "results": chunk}).encode())
        parts = u.path.strip("/").split("/")
        if len(parts) == 4 and parts[1] == "documents" and parts[3] in ("thumb", "download"):
            f = "thumb.png" if parts[3] == "thumb" else "book.pdf"
            return self.send(200, open(os.path.join(HERE, f), "rb").read(), "image/png" if f.endswith("png") else "application/pdf")
        self.send(404, b"{}")
    def do_POST(self):
        if CF and "CF_Authorization=" + CF_OK + "" not in (self.headers.get("Cookie") or ""):
            self.send_response(302); self.send_header("Location", "/cdn-cgi/access/login"); self.end_headers(); return
        if self.path == "/api/documents/post_document/":
            if self.headers.get("Authorization") != "Token test-token":
                return self.send(401, b'{"detail":"Invalid token."}')
            body = self.rfile.read(int(self.headers["Content-Length"])) if self.headers.get("Content-Length") else self._chunked()
            ok = b'name="tags"' in body and b"%PDF" in body
            print("UPLOAD received:", len(body), "bytes, tags+pdf present:", ok, flush=True)  # nothing is stored
            return self.send(200 if ok else 400, b'"mock-task-id"')
        if self.path == "/api/token/":
            form = parse_qs(self.rfile.read(int(self.headers.get("Content-Length", 0))).decode())
            if form.get("username") == ["reader"] and form.get("password") == ["pw"]:
                return self.send(200, b'{"token": "test-token"}')
            return self.send(400, b'{"non_field_errors": ["Unable to log in with provided credentials."]}')
        self.send(405, b"read-only mock")
    def _chunked(self):
        out = b""
        while True:
            n = int(self.rfile.readline().strip() or b"0", 16)
            if n == 0: self.rfile.readline(); return out
            out += self.rfile.read(n); self.rfile.readline()

    def do_PUT(self): self.send(405, b"read-only mock")
    do_PATCH = do_DELETE = do_PUT
ThreadingHTTPServer(("127.0.0.1", int(os.environ.get("PORT", "8765"))), H).serve_forever()
