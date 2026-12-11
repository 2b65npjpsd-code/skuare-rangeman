# Builds the Skuare Rangeman debug APK without installing Android tools on the host.
# Used by build-rangeman.sh. Needs internet access to Google's Android servers and Maven Central.
FROM eclipse-temurin:21-jdk

ARG CMDLINE_TOOLS=commandlinetools-linux-13114758_latest.zip
ENV ANDROID_HOME=/opt/android-sdk
ENV PATH=$PATH:/opt/android-sdk/cmdline-tools/latest/bin

RUN apt-get update && apt-get install -y --no-install-recommends unzip curl git && rm -rf /var/lib/apt/lists/* \
	&& mkdir -p /opt/android-sdk/cmdline-tools \
	&& curl -fsSL -o /tmp/tools.zip https://dl.google.com/android/repository/${CMDLINE_TOOLS} \
	&& unzip -q /tmp/tools.zip -d /opt/android-sdk/cmdline-tools \
	&& mv /opt/android-sdk/cmdline-tools/cmdline-tools /opt/android-sdk/cmdline-tools/latest \
	&& rm /tmp/tools.zip \
	# The Android Gradle plugin downloads the platform and build tools it needs, once the licences are accepted
	&& yes | sdkmanager --licenses > /dev/null

WORKDIR /src
