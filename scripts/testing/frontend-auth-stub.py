from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path == "/api/me":
            if self.headers.get("Cookie") == "session=valid":
                self.send_response(200)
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
