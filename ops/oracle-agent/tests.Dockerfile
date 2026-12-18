FROM node:22-bookworm-slim
WORKDIR /app
COPY --chown=node:node web/package*.json web/
COPY --chown=node:node network/package*.json network/
COPY --chown=node:node relay/package*.json relay/
RUN chown -R node:node /app
USER node
RUN npm --prefix web ci && npm --prefix network ci && npm --prefix relay ci && npm cache clean --force
CMD ["timeout", "600", "sh", "-ec", "tar --no-same-owner -xf -; npm --prefix relay test; npm --prefix web test"]
