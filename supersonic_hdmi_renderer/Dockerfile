FROM node:20-bookworm-slim

ENV DEBIAN_FRONTEND=noninteractive \
    PLAYWRIGHT_BROWSERS_PATH=/ms-playwright \
    NODE_ENV=production

WORKDIR /app

COPY package.json ./
RUN npm install --omit=dev && \
    npx playwright install --with-deps firefox && \
    apt-get clean && \
    rm -rf /var/lib/apt/lists/*

COPY server.mjs ./

EXPOSE 8099

CMD ["node", "server.mjs"]
