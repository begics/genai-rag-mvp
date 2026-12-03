FROM nginxinc/nginx-unprivileged:1.29-alpine

COPY frontend-service/nginx/default.conf /etc/nginx/conf.d/default.conf
COPY frontend-service/nginx/security-headers.conf /etc/nginx/snippets/frontend-security-headers.conf
COPY frontend-service/nginx/backend-proxy.conf /etc/nginx/snippets/backend-proxy.conf
COPY frontend-service/public/ /usr/share/nginx/html/
