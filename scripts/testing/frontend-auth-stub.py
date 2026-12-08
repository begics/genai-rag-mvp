from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path in ("/security/me", "/security/page-access"):
            if self.headers.get("Cookie") == "session=valid":
                self.send_response(200)
            elif self.headers.get("Cookie") == "session=limited" and self.path == "/security/me":
                self.send_response(200)
            elif self.headers.get("Cookie") == "session=limited":
                self.send_response(403)
            else:
                self.send_response(401)
        elif self.path.startswith("/sign-in"):
            self.send_response(302)
            self.send_header("Location", "/oauth2/authorization/keycloak")
        else:
            self.send_response(404)
        self.end_headers()

    def log_message(self, format, *args):
        pass


ThreadingHTTPServer(("0.0.0.0", 8080), Handler).serve_forever()
