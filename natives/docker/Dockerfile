FROM --platform=linux/amd64 ubuntu:22.04@sha256:9abcaffc92a5279fff3a6a41635c0800ea33e528425fb389658806476e7defde
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update && apt-get install -y --no-install-recommends \
    autoconf python3 python-is-python3 unzip zip systemtap-sdt-dev libxtst-dev libasound2-dev libelf-dev \
    libfontconfig1-dev libx11-dev libxext-dev libxrandr-dev libxrender-dev libxt-dev libcups2-dev \
    wget curl ca-certificates gcc g++ git file make cmake xz-utils patch bzip2 \
    openjdk-8-jdk openjdk-17-jdk openjdk-21-jdk && rm -rf /var/lib/apt/lists/*
WORKDIR /opt
RUN wget -q https://dl.google.com/android/repository/android-ndk-r27b-linux.zip \
    && echo "33e16af1a6bbabe12cad54b2117085c07eab7e4fa67cdd831805f0e94fd826c1  android-ndk-r27b-linux.zip" | sha256sum -c - \
    && unzip -q android-ndk-r27b-linux.zip && rm android-ndk-r27b-linux.zip
RUN wget -q https://dl.google.com/android/repository/android-ndk-r28-linux.zip \
    && echo "a186b67e8810cb949514925e4f7a2255548fb55f5e9b0824a6430d012c1b695b  android-ndk-r28-linux.zip" | sha256sum -c - \
    && unzip -q android-ndk-r28-linux.zip && rm android-ndk-r28-linux.zip
RUN wget -q -O jdk25.tar.gz https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.1%2B8/OpenJDK25U-jdk_x64_linux_hotspot_25.0.1_8.tar.gz \
    && echo "8daf77d1aacffe38c9889689bc224a13557de77559d9a5bb91991e6a298baa0d  jdk25.tar.gz" | sha256sum -c - \
    && mkdir jdk25 && tar xzf jdk25.tar.gz -C jdk25 --strip-components=1 && rm jdk25.tar.gz
WORKDIR /work
RUN apt-get update && apt-get install -y --no-install-recommends ant automake libtool ninja-build pkg-config bison flex python3-pip glslang-tools \
    && rm -rf /var/lib/apt/lists/* && pip3 install --no-cache-dir meson==1.5.2 mako==1.3.5 pyyaml==6.0.2 packaging==24.1
RUN pip3 install --no-cache-dir cmake==3.31.6
