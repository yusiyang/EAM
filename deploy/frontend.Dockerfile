FROM node:24-alpine AS build
WORKDIR /src
COPY website/frontend/package*.json ./
RUN npm ci --no-audit --no-fund
COPY website/frontend/ .
RUN npm run build

FROM nginx:alpine
COPY deploy/nginx-eam.conf /etc/nginx/conf.d/default.conf
COPY --from=build /src/dist/ /usr/share/nginx/html/
EXPOSE 8080
