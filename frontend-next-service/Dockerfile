FROM node:24-alpine AS mockup-views
WORKDIR /generator
COPY frontend-next-service/public/index.html ./index.html
COPY frontend-next-service/public/files.html ./files.html
COPY frontend-next-service/public/ops.html ./ops.html
COPY frontend-next-service/public/mockups/generate-views.mjs ./generate-views.mjs
RUN mkdir -p /generated && node ./generate-views.mjs /generator /generated/views.generated.js

FROM nginxinc/nginx-unprivileged:1.31-alpine@sha256:b5047b9b76845eac124358373c6852377c52e4b05834a47647e955dd91cb8f1e AS shell
USER root
COPY frontend-service/public/ /legacy/
COPY frontend-next-service/public/ /new/
COPY frontend-next-service/shared-assets.txt /shared-assets.txt
COPY --from=mockup-views /generated/views.generated.js /new/mockups/views.generated.js
RUN set -eu; \
    mkdir -p /build; \
    cp -R /new/. /build/; \
    rm -f /build/mockups/generate-views.mjs; \
    while IFS= read -r asset || [ -n "$asset" ]; do \
      case "$asset" in ''|\#*) continue ;; /*|*..*) echo "Invalid shared asset path: $asset" >&2; exit 1 ;; esac; \
      if [ ! -f "/legacy/$asset" ]; then echo "Missing approved legacy asset: $asset" >&2; exit 1; fi; \
      if [ -e "/build/$asset" ]; then echo "Shared asset is already owned by frontend-next: $asset" >&2; exit 1; fi; \
      mkdir -p "/build/$(dirname "$asset")"; \
      cp "/legacy/$asset" "/build/$asset"; \
    done < /shared-assets.txt
RUN set -eu; \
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
COPY --chmod=644 frontend-next-service/nginx/default.conf /etc/nginx/conf.d/default.conf
COPY --chmod=644 frontend-service/nginx/security-headers.conf /etc/nginx/snippets/frontend-security-headers.conf
COPY --chmod=644 frontend-service/nginx/backend-proxy.conf /etc/nginx/snippets/backend-proxy.conf
COPY --from=shell /build/ /usr/share/nginx/html/
USER 101