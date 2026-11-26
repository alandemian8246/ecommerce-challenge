FROM node:20-bookworm-slim AS node

FROM clojure:temurin-21-tools-deps-bookworm-slim AS build
COPY --from=node /usr/local/bin/node /usr/local/bin/node
COPY --from=node /usr/local/lib/node_modules /usr/local/lib/node_modules
RUN ln -s /usr/local/lib/node_modules/npm/bin/npm-cli.js /usr/local/bin/npm \
 && ln -s /usr/local/lib/node_modules/npm/bin/npx-cli.js /usr/local/bin/npx
WORKDIR /app

COPY deps.edn ./
RUN clojure -P && clojure -P -M:test && clojure -P -M:cljs && clojure -P -T:build

COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund

COPY shadow-cljs.edn build.clj ./
COPY resources resources
COPY src src
COPY test test
COPY data data

RUN npx shadow-cljs release app
RUN clojure -M:test
RUN clojure -T:build uber

FROM build AS test
CMD ["clojure", "-M:test"]

FROM eclipse-temurin:21-jre AS runtime
RUN useradd --system --uid 10001 --no-create-home shop
WORKDIR /app
COPY --from=build /app/target/shop.jar /app/shop.jar
USER shop
EXPOSE 3000
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/shop.jar"]
