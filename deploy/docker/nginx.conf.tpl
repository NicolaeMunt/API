# GENERATED from nginx.conf.tpl by generate.sh - edit the template, not this file.
# Same rules as deploy/nginx/gamevault, but the upstream lists the API containers.

# Docker's embedded DNS; "resolve" below re-resolves the containers' IPs
# when they are recreated, so nginx doesn't need a restart.
resolver 127.0.0.11 valid=10s ipv6=off;

upstream gamevault_api {
    zone gamevault_api 64k;
    least_conn;
__UPSTREAM_SERVERS__
    keepalive 32;
}

limit_req_zone $binary_remote_addr zone=api_limit:10m rate=20r/s;

server {
    listen 80;
    server_name localhost;

    access_log /dev/stdout;
    error_log  /dev/stderr warn;

    client_max_body_size 2m;

    gzip on;
    gzip_types application/json application/xml;
    gzip_min_length 1024;

    location /api/ {
        limit_req zone=api_limit burst=40 nodelay;
        limit_req_status 429;

        proxy_pass http://gamevault_api;

        proxy_http_version 1.1;
        proxy_set_header Connection "";

        proxy_set_header Host              $host;
        proxy_set_header X-Real-IP         $remote_addr;
        proxy_set_header X-Forwarded-For   $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;

        proxy_connect_timeout 3s;
        proxy_send_timeout    15s;
        proxy_read_timeout    15s;

        proxy_next_upstream     error timeout http_502 http_503 http_504;
        proxy_next_upstream_tries 2;
    }

    location /whoami {
        proxy_pass http://gamevault_api;
        proxy_set_header Host            $host;
        proxy_set_header X-Real-IP       $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    }

    location /actuator/health {
        proxy_pass http://gamevault_api;
        proxy_set_header Host $host;   # default "gamevault_api" is rejected by Tomcat (400)
        access_log off;
    }

    location / {
        return 404;
    }
}
