FROM ubuntu:14.04

ARG UID=1000
ARG GID=1000

ENV DEBIAN_FRONTEND=noninteractive

RUN apt-get update && apt-get install -y --no-install-recommends \
    openjdk-7-jdk \
    python \
    python-markdown \
    git-core \
    gnupg \
    flex \
    bison \
    gperf \
    build-essential \
    zip \
    curl \
    zlib1g-dev \
    gcc-multilib \
    g++-multilib \
    libc6-dev-i386 \
    lib32ncurses5-dev \
    x11proto-core-dev \
    libx11-dev \
    lib32z1-dev \
    ccache \
    libgl1-mesa-dev \
    libxml2-utils \
    xsltproc \
    unzip \
    bc \
    cpio \
    lzop \
    xz-utils \
    libssl-dev \
    && rm -rf /var/lib/apt/lists/*

RUN groupadd -g ${GID} antigravity || true \
    && useradd -m -u ${UID} -g ${GID} -s /bin/bash antigravity || true

ENV EXPERIMENTAL_USE_JAVA7=true \
    USER=antigravity \
    USE_CCACHE=1 \
    CCACHE_DIR=/home/antigravity/supersonic-rom/.ccache \
    LC_ALL=C

USER antigravity
WORKDIR /home/antigravity/supersonic-rom/src
