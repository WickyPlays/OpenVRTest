import ctypes
import os
import subprocess
import sys

_SIMULATOR_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
_WLAN_SCRIPT_DIR = os.path.join(_SIMULATOR_DIR, "script")
_WLAN_GET_SCRIPT = os.path.join(_WLAN_SCRIPT_DIR, "get_wifi_autoconfig.cmd")
_WLAN_ENABLE_SCRIPT = os.path.join(_WLAN_SCRIPT_DIR, "enable_wifi_autoconfig.cmd")
_WLAN_DISABLE_SCRIPT = os.path.join(_WLAN_SCRIPT_DIR, "disable_wifi_autoconfig.cmd")

def is_admin() -> bool:
    try:
        return bool(ctypes.windll.shell32.IsUserAnAdmin())
    except Exception:
        return False

def relaunch_as_admin(entry_script: str | None = None) -> bool:
    target_script = os.path.abspath(entry_script) if entry_script else os.path.join(_SIMULATOR_DIR, "main.py")
    try:
        params = subprocess.list2cmdline([target_script, *sys.argv[1:]])
        ret = ctypes.windll.shell32.ShellExecuteW(
            None,
            "runas",
            sys.executable,
            params,
            _SIMULATOR_DIR,
            0,
        )
        return ret > 32
    except Exception:
        return False

def get_wlan_autoconfig_enabled(interface: str = "Wi-Fi") -> bool | None:
    try:
        res = subprocess.run(
            ["cmd", "/c", _WLAN_GET_SCRIPT, "/nopause", interface],
            capture_output=True,
            text=True,
            timeout=5,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        out = res.stdout.strip().lower()
        if out == "enabled":
            return True
        if out == "disabled":
            return False
    except Exception:
        pass
    return None

def set_wlan_autoconfig(enabled: bool, interface: str = "Wi-Fi") -> tuple[bool, str]:
    script = _WLAN_ENABLE_SCRIPT if enabled else _WLAN_DISABLE_SCRIPT
    try:
        res = subprocess.run(
            ["cmd", "/c", script, "/nopause", interface],
            capture_output=True,
            text=True,
            timeout=20,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        actual = get_wlan_autoconfig_enabled(interface)
        if actual is enabled:
            return True, ("auto-config: ON" if enabled else "auto-config: OFF (low-jitter)")
        if res.returncode != 0:
            return False, "Admin elevation canceled or failed"
        return False, "Failed to update Wi-Fi auto-config"
    except Exception as err:
        return False, f"Wi-Fi auto-config error: {err}"
