# Included inside a location. Keep the URI prefix (no slash on proxy_pass).
# Set the upstream port to HOST_PORT on this same host.
proxy_pass http://127.0.0.1:8080;
proxy_http_version 1.1;
proxy_set_header Connection "";
proxy_set_header Host $host;
proxy_set_header X-Real-IP $remote_addr;
proxy_set_header X-Forwarded-For $remote_addr;
proxy_set_header X-Forwarded-Proto $scheme;
proxy_pass_request_headers on;
proxy_set_header Authorization $http_authorization;
proxy_set_header Cookie $http_cookie;
proxy_set_header Origin $http_origin;
proxy_set_header Upload-Offset $http_upload_offset;
proxy_set_header X-Delivery $http_x_delivery;

# Decimal bytes. Include at least 1 MB above FILE_CEILING_MB for framing.
client_max_body_size 500000000;
client_body_timeout 300s;
proxy_connect_timeout 10s;
proxy_send_timeout 300s;
proxy_read_timeout 300s;
send_timeout 300s;
proxy_request_buffering off;
proxy_buffering off;
proxy_cache off;
proxy_redirect off;
# No static alias to /data. All downloads pass through Ktor.
limit_except GET POST PATCH DELETE { deny all; }
