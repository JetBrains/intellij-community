FROM --platform=${TARGETPLATFORM} debian


RUN  \
  apt-get update && apt-get install --no-install-recommends -y \
  default-jdk gcc git openssh-client less curl \
  libxtst-dev libxext-dev libxrender-dev libfreetype6-dev \
  libfontconfig1 libgtk2.0-0 libxslt1.1 libxxf86vm1 xvfb procps net-tools \
  xorg x11-apps \
  && rm -rf /var/lib/apt/lists/* \
  && useradd -ms /bin/bash developer


WORKDIR /opt/idea
EXPOSE 7777 7778
ENV DISPLAY=:0
ENV XAUTHORITY=/tmp/xauth/Xauthority

USER developer
ENV HOME /home/developer

HEALTHCHECK --interval=1s CMD true