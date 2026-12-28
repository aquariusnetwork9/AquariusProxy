import os
import platform
import shlex
import subprocess
import time
from collections import deque
from pathlib import Path

import launch_platform
from jdk_install import get_java_instance
from launcher_paths import APP_ROOT, LAUNCH_DIR
from log import info, warn, critical_error, critical_exception

default_java_xmx = 300

default_java_args = """\
-XX:+IgnoreUnrecognizedVMOptions -XX:+UnlockExperimentalVMOptions -XX:+UseG1GC -Xms32m -XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=20 -XX:G1PeriodicGCInterval=30000 -XX:TrimNativeHeapInterval=30000 -XX:+PerfDisableSharedMem -XX:-UseBASE64Intrinsics"""

# the JVM sizes its GC structures and thread pools for every core
if (os.cpu_count() or 0) > 4:
    default_java_args += " -XX:ActiveProcessorCount=4"

java24_addnl_args = """\
-XX:+UseCompactObjectHeaders --sun-misc-unsafe-memory-access=allow --enable-native-access=ALL-UNNAMED"""

java26_addnl_args = """\
--enable-final-field-mutation=ALL-UNNAMED"""

default_native_xmx = 225

bootloop_threshold = 10
bootloop_window = 60
launch_history = deque()


def git_build():
    wrapper = APP_ROOT / ("gradlew.bat" if platform.system() == "Windows" else "gradlew")
    command = f"{_quote_path(wrapper)} build --no-daemon"
    info(f"> {command}")
    try:
        subprocess.run(command, shell=True, cwd=APP_ROOT, check=True)
    except subprocess.CalledProcessError as e:
        critical_exception("Error building application")


def native_args(custom):
    # args saved for java would stop the native build from starting
    args = (custom or "").split()
    kept = [a for a in args if a.startswith(("-Xmx", "-Xms", "-Xmn", "-D"))]
    if len(kept) != len(args):
        info(f"Ignoring Java-only JVM args: {' '.join(a for a in args if a not in kept)}")
    if not any(a.startswith("-Xmx") for a in kept):
        kept.append(f"-Xmx{default_native_xmx}M")
    return " ".join(kept)


def launch_native(config, executable_name):
    executable = LAUNCH_DIR / executable_name
    if not executable.is_file():
        critical_error(f"{executable_name} executable not found")
    command = f"{_quote_path(executable)} {native_args(config.custom_jvm_args)}"
    info(f"> {command}")
    _record_launch()
    before = time.time()
    try:
        subprocess.run(command, shell=True, cwd=APP_ROOT, check=True)
    except subprocess.CalledProcessError as e:
        if e.returncode == 69:
            critical_error("Shutdown requested by user.")
        if config.custom_jvm_args is not None:
            after = time.time()
            if after - before <= 1:
                config.custom_jvm_args = None
                config.write_launch_config()
                warn("Resetting custom JVM args and retrying.")
                return
        critical_exception("Error launching application")


def launch_java(config):
    java_instance = get_java_instance(launch_platform.min_java_version(config))
    if java_instance is None or java_instance.path is None or java_instance.version is None:
        critical_error("Java not found")
    java_executable = java_instance.path
    info(f"Using Java installation: {java_instance}")
    java_version = int(java_instance.version.major)
    if not (LAUNCH_DIR / "AquariusProxy.jar").is_file():
        critical_error("AquariusProxy.jar not found")
    if config.custom_jvm_args is not None and config.custom_jvm_args != "":
        jvm_args = config.custom_jvm_args
        # if jvm args only contain -Xmx<int><unit>, add default args
        if jvm_args.startswith("-Xmx") and len(jvm_args.split(" ")) == 1:
            jvm_args += " " + default_java_args
            if java_version in (24, 25, 26, 27):
                jvm_args += " " + java24_addnl_args
            if java_version in (26, 27):
                jvm_args += " " + java26_addnl_args
    else:
        jvm_args = default_java_args
        if java_version in (24, 25, 26, 27):
            jvm_args += " " + java24_addnl_args
        if java_version in (26, 27):
            jvm_args += " " + java26_addnl_args
    if "-Xmx" not in jvm_args:
        jvm_args += f" -Xmx{default_java_xmx}M"
    command = f"{_quote_path(java_executable)} {jvm_args} -jar {_quote_path(LAUNCH_DIR / 'AquariusProxy.jar')}"
    info(f"> {command}")
    _record_launch()
    before = time.time()
    try:
        subprocess.run(command, shell=True, cwd=APP_ROOT, check=True)
    except subprocess.CalledProcessError as e:
        if e.returncode == 69:
            critical_error("Shutdown requested by user.")
        if config.custom_jvm_args is not None:
            after = time.time()
            if after - before <= 1:
                config.custom_jvm_args = None
                config.write_launch_config()
                warn("Resetting custom JVM args and retrying.")
                return
        critical_exception("Error launching application")


def launch_git(config):
    git_build()
    if config.custom_jvm_args is not None and config.custom_jvm_args != "":
        jvm_args = config.custom_jvm_args
        if jvm_args.startswith("-Xmx") and len(jvm_args.split(" ")) == 1:
            jvm_args += " " + default_java_args
    else:
        jvm_args = default_java_args
    if "-Xmx" not in jvm_args:
        jvm_args += f" -Xmx{default_java_xmx}M"
    toolchain = APP_ROOT / "build" / ("java_toolchain.bat" if platform.system() == "Windows" else "java_toolchain")
    jar = APP_ROOT / "build" / "libs" / "AquariusProxy.jar"
    command = f"{_quote_path(toolchain)} {jvm_args} -jar {_quote_path(jar)}"
    info(f"> {command}")
    _record_launch()
    before = time.time()
    try:
        subprocess.run(command, shell=True, cwd=APP_ROOT, check=True)
    except subprocess.CalledProcessError as e:
        if e.returncode == 69:
            critical_error("Shutdown requested by user.")
        if config.custom_jvm_args is not None:
            after = time.time()
            if after - before <= 1:
                config.custom_jvm_args = None
                config.write_launch_config()
                warn("Resetting custom JVM args and retrying.")
                return
        critical_exception("Error launching application: %s")


def launcher_exec(config):
    info("Launching AquariusProxy...")
    check_bootloop()
    if config.release_channel == "git":
        launch_git(config)
    elif config.release_channel.startswith("java"):
        launch_java(config)
    elif config.release_channel.startswith("linux"):
        launch_native(config, "AquariusProxy")
    elif config.release_channel.startswith("windows"):
        launch_native(config, "AquariusProxy.exe")
    else:
        critical_error(f"Invalid release channel: {config.release_channel}")


def _record_launch():
    now = time.time()
    launch_history.append(now)


def _launch_count_in_window():
    now = time.time()
    cutoff = now - bootloop_window
    return sum(1 for t in launch_history if t >= cutoff)


def check_bootloop():
    count = _launch_count_in_window()
    if count > bootloop_threshold:
        critical_error(f"Possible bootloop detected {count} launches within {bootloop_window} seconds. ")


def _quote_path(path: Path) -> str:
    """Quote a native filesystem path without changing the JVM argument string."""
    if platform.system() == "Windows":
        return f'"{path}"'
    return shlex.quote(str(path))
