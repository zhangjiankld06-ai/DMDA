#!/bin/bash
# ============================================================
# Maven 启动包装脚本（Git Bash 专用）
# 说明：Git Bash 下 bin/mvn 的路径转换有兼容问题，这里直接用
#       java 启动 Maven 内核，效果与 mvn 命令完全一致
# 用法：./mvn.sh <maven 参数>   例：./mvn.sh spring-boot:run
# ============================================================
JAVA="C:/Program Files/Java/jdk-24/bin/java.exe"
MVN_HOME="D:/apache-maven-3.9.11"

exec "$JAVA" --enable-native-access=ALL-UNNAMED \
  -Djava.net.preferIPv4Stack=true \
  -Djava.net.useSystemProxies=true \
  -classpath "$MVN_HOME/boot/plexus-classworlds-2.9.0.jar" \
  "-Dclassworlds.conf=$MVN_HOME/bin/m2.conf" \
  "-Dmaven.home=$MVN_HOME" \
  "-Dlibrary.jansi.path=$MVN_HOME/lib" \
  "-Dmaven.multiModuleProjectDirectory=$(pwd)" \
  org.codehaus.plexus.classworlds.launcher.Launcher "$@"
