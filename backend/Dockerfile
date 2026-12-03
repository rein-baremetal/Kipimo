# Build a fully static kipimod and ship it in an empty image. No package manager, no shell, no libc in the final layer.
FROM debian:bookworm-slim AS build
RUN apt-get update && apt-get install -y --no-install-recommends g++ make && rm -rf /var/lib/apt/lists/*
WORKDIR /src
COPY src ./src
COPY tests ./tests
COPY Makefile .
RUN g++ -std=c++17 -O2 -static -pthread -D_FORTIFY_SOURCE=2 -fstack-protector-strong -o /kipimod src/main.cpp \
 && g++ -std=c++17 -O2 -pthread -o /kipimo_tests tests/test_main.cpp && /kipimo_tests
FROM scratch
COPY --from=build /kipimod /kipimod
USER 10001:10001
ENV KIPIMO_HOST=0.0.0.0 KIPIMO_PORT=8080 KIPIMO_DATA=/data KIPIMO_TRUST_PROXY=1
VOLUME /data
EXPOSE 8080
ENTRYPOINT ["/kipimod"]
