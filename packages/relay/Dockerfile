# Build from the repo root: docker build -f packages/relay/Dockerfile -t opencoms-relay .
FROM node:22-slim AS build
WORKDIR /app
RUN corepack enable
COPY pnpm-workspace.yaml package.json pnpm-lock.yaml ./
COPY packages/relay/package.json packages/relay/
RUN pnpm install --frozen-lockfile --filter @opencoms/relay...
COPY packages/relay packages/relay
RUN pnpm --filter @opencoms/relay build && pnpm --filter @opencoms/relay deploy --prod --legacy /out

FROM node:22-slim
WORKDIR /app
COPY --from=build /out .
ENV PORT=8787 NODE_ENV=production
EXPOSE 8787
USER node
CMD ["node", "dist/cli.js"]
