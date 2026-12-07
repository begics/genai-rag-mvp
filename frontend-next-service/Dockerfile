FROM nginxinc/nginx-unprivileged:1.31-alpine@sha256:b5047b9b76845eac124358373c6852377c52e4b05834a47647e955dd91cb8f1e AS shell
USER root
COPY frontend-service/public/ /build/
COPY frontend-next-service/public/ /build/
RUN set -eu; \
    for page in index.html files.html ops.html; do \
      if ! grep -q 'href="/app-shell.css"' "/build/$page"; then \
        sed -i 's|</head>|<link rel="stylesheet" href="/app-shell.css"></head>|' "/build/$page"; \
      fi; \
      if ! grep -q 'src="/app-shell.js"' "/build/$page"; then \
        sed -i 's|</body>|<script src="/app-shell.js" defer></script></body>|' "/build/$page"; \
      fi; \
    done; \
    chmod -R a+rX /build; \
    cd /build; \
    build_id="$(find . -type f | LC_ALL=C sort | xargs sha256sum | sha256sum | cut -c1-12)"; \
    grep -q "'__BUILD_ID__'" sw.js; \
    sed -i "s/'__BUILD_ID__'/'${build_id}'/" sw.js; \
    grep -q "'${build_id}'" sw.js; \
    find . -type f \( -name '*.js' -o -name '*.css' -o -name '*.html' -o -name '*.svg' -o -name '*.webmanifest' \) \
      -exec gzip -9 -k {} +

FROM nginxinc/nginx-unprivileged:1.31-alpine@sha256:b5047b9b76845eac124358373c6852377c52e4b05834a47647e955dd91cb8f1e

USER root
RUN mkdir -p /etc/nginx/snippets && chmod 755 /etc/nginx/snippets
COPY --chmod=644 frontend-service/nginx/default.conf /etc/nginx/conf.d/default.conf
COPY --chmod=644 frontend-service/nginx/security-headers.conf /etc/nginx/snippets/frontend-security-headers.conf
COPY --chmod=644 frontend-service/nginx/backend-proxy.conf /etc/nginx/snippets/backend-proxy.conf
COPY --from=shell /build/ /usr/share/nginx/html/
USER 101