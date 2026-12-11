import ctypes
import importlib.util
import math
import os
import socket
import struct
import threading
import time
import cv2
import flet as ft

from core.wifi_config import (
    get_wlan_autoconfig_enabled,
    is_admin,
    relaunch_as_admin,
    set_wlan_autoconfig,
)

_BASE_DIR = os.path.dirname(os.path.abspath(__file__))
_POSE_TRACKER_PATH = os.path.join(_BASE_DIR, "mediapipe.py")
_pose_spec = importlib.util.spec_from_file_location("pose_tracker", _POSE_TRACKER_PATH)
pose_tracker = importlib.util.module_from_spec(_pose_spec)
_pose_spec.loader.exec_module(pose_tracker)

HOST = "127.0.0.1"
ROT_SPEED_DEG_PER_SEC = 60.0
MOVE_SPEED_M_PER_SEC = 0.5
CAMERA_SMOOTH_ALPHA = 0.35

# Windows virtual-key codes for simultaneous smooth key-hold detection
KEY_BINDINGS: list[tuple[int, str, str]] = [
    (0x57, "LEFT_HAND", "ROT_UP"),      # W
    (0x41, "LEFT_HAND", "ROT_LEFT"),    # A
    (0x53, "LEFT_HAND", "ROT_DOWN"),    # S
    (0x44, "LEFT_HAND", "ROT_RIGHT"),   # D
    (0x26, "RIGHT_HAND", "ROT_UP"),     # Arrow Up
    (0x25, "RIGHT_HAND", "ROT_LEFT"),   # Arrow Left
    (0x28, "RIGHT_HAND", "ROT_DOWN"),   # Arrow Down
    (0x27, "RIGHT_HAND", "ROT_RIGHT"),  # Arrow Right
]

ARROW_VKS = (0x25, 0x26, 0x27, 0x28)  # Left, Up, Right, Down

def is_vk_down(vk: int) -> bool:
    return bool(ctypes.windll.user32.GetAsyncKeyState(vk) & 0x8000)

def is_any_arrow_down() -> bool:
    return any(is_vk_down(vk) for vk in ARROW_VKS)

DEVICE_CONFIGS = {
    "LEFT_HAND": {
        "label": "Left Hand",
        "short": "L",
        "port": 9997,
        "default_pos": (-0.25, 1.10, -0.35),
    },
    "HMD": {
        "label": "HMD",
        "short": "HMD",
        "port": 9999,
        "default_pos": (0.0, 1.60, 0.0),
    },
    "RIGHT_HAND": {
        "label": "Right Hand",
        "short": "R",
        "port": 9998,
        "default_pos": (0.25, 1.10, -0.35),
    },
}

def euler_to_quat(yaw_deg: float, pitch_deg: float) -> tuple[float, float, float, float]:
    half_y = math.radians(yaw_deg) * 0.5
    half_p = math.radians(pitch_deg) * 0.5
    cy, sy = math.cos(half_y), math.sin(half_y)
    cp, sp = math.cos(half_p), math.sin(half_p)
    qw = cy * cp
    qx = cy * sp
    qy = sy * cp
    qz = -sy * sp
    return qw, qx, qy, qz

def main(page: ft.Page):
    running_as_admin = is_admin()
    page.title = "VR Movement & Rotation D-Pads (Admin)" if running_as_admin else "VR Movement & Rotation D-Pads"
    page.window.width = 940
    page.window.height = 680
    page.window.min_width = 300
    page.window.min_height = 280
    page.window.resizable = True
    page.window.always_on_top = False
    page.horizontal_alignment = ft.CrossAxisAlignment.CENTER
    page.vertical_alignment = ft.MainAxisAlignment.CENTER
    page.scroll = ft.ScrollMode.AUTO
    page.padding = 16

    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    state_lock = threading.Lock()
    mouse_held: set[tuple[str, str]] = set()
    kb_held: set[tuple[str, str]] = set()
    pad_boxes: dict[tuple[str, str], tuple[ft.Container, object, object]] = {}
    responsive_pads: list[tuple[ft.Container, ft.Icon, str]] = []
    mini_dpad_containers: list[ft.Container] = []
    mini_dpad_centers: list[ft.Container] = []
    hand_pill_buttons: list[tuple[ft.Container, ft.Icon, ft.Text]] = []
    responsive_buttons: list[dict] = []
    speed_sliders: list[ft.Slider] = []
    title_texts: list[ft.Text] = []
    window_focused = True
    running = True

    device_state = {
        target: {
            "px": cfg["default_pos"][0],
            "py": cfg["default_pos"][1],
            "pz": cfg["default_pos"][2],
            "yaw": 0.0,
            "pitch": 0.0,
            "rot_speed": ROT_SPEED_DEG_PER_SEC,
            "trigger": 0.0,
            "menu": 0,
            "grip": 0,
        }
        for target, cfg in DEVICE_CONFIGS.items()
    }
    hmd_offset_mode = False
    hmd_cam_speed = 1.5
    hmd_offset = {
        "px": 0.0,
        "py": 0.0,
        "pz": 0.0,
        "yaw": 0.0,
        "pitch": 0.0,
    }

    status_text = ft.Text(
        "Ready — WASD: Left Rotate | Arrows: Right Rotate | Mini D-pad: XZ | Side: Y",
        size=13,
        text_align=ft.TextAlign.CENTER,
    )
    conn_status = ft.Text("Not tested", size=13, color=ft.Colors.GREY)
    hmd_title_text = ft.Text("HMD", size=14, weight=ft.FontWeight.BOLD)
    hmd_offset_readout = ft.Text("Offset: (0.00, 0.00, 0.00) Y:0° P:0°", size=11, color=ft.Colors.GREY)

    def make_responsive_button(text: str, icon, tooltip: str, on_click) -> dict:
        full_btn = ft.Button(text, icon=icon, tooltip=tooltip, on_click=on_click)
        icon_btn = ft.IconButton(icon=icon, tooltip=tooltip, on_click=on_click, visible=False)
        holder = ft.Row(controls=[full_btn, icon_btn], tight=True, spacing=0)
        entry = {"holder": holder, "full": full_btn, "icon": icon_btn}
        responsive_buttons.append(entry)
        return entry

    def format_hmd_offset() -> str:
        return (
            f"Offset: ({hmd_offset['px']:+.2f}, {hmd_offset['py']:+.2f}, {hmd_offset['pz']:+.2f}) "
            f"Y:{hmd_offset['yaw']:+.0f}° P:{hmd_offset['pitch']:+.0f}°"
        )

    def send_hmd_offset():
        qw, qx, qy, qz = euler_to_quat(hmd_offset["yaw"], hmd_offset["pitch"])
        pkt = struct.pack(
            "<4sfffffff",
            b"HOFF",
            hmd_offset["px"], hmd_offset["py"], hmd_offset["pz"],
            qw, qx, qy, qz,
        )
        try:
            sock.sendto(pkt, (HOST, DEVICE_CONFIGS["HMD"]["port"]))
        except OSError:
            pass

    def send_device_pose(target: str):
        st = device_state[target]
        qw, qx, qy, qz = euler_to_quat(st["yaw"], st["pitch"])
        if target in ("LEFT_HAND", "RIGHT_HAND"):
            pkt = struct.pack(
                "<ffffffffBB",
                st["px"], st["py"], st["pz"],
                qw, qx, qy, qz,
                st["trigger"],
                st["menu"],
                st["grip"],
            )
        else:
            pkt = struct.pack("<fffffff", st["px"], st["py"], st["pz"], qw, qx, qy, qz)
        try:
            sock.sendto(pkt, (HOST, DEVICE_CONFIGS[target]["port"]))
        except OSError:
            pass

    def send_hand_pos(target: str):
        """Send 12-byte HandPosPacket (px, py, pz) so camera tracking never overwrites Android gyro/buttons."""
        st = device_state[target]
        pkt = struct.pack("<fff", st["px"], st["py"], st["pz"])
        try:
            sock.sendto(pkt, (HOST, DEVICE_CONFIGS[target]["port"]))
        except OSError:
            pass

    def reset_device(target: str):
        cfg = DEVICE_CONFIGS[target]
        with state_lock:
            if target == "HMD" and hmd_offset_mode:
                hmd_offset["px"] = 0.0
                hmd_offset["py"] = 0.0
                hmd_offset["pz"] = 0.0
                hmd_offset["yaw"] = 0.0
                hmd_offset["pitch"] = 0.0
                send_hmd_offset()
                hmd_offset_readout.value = format_hmd_offset()
                status_text.value = "Reset HMD Offset"
            else:
                st = device_state[target]
                st["px"], st["py"], st["pz"] = cfg["default_pos"]
                st["yaw"] = 0.0
                st["pitch"] = 0.0
                st["trigger"] = 0.0
                st["menu"] = 0
                st["grip"] = 0
                send_device_pose(target)
                status_text.value = f"Reset {cfg['label']}"
        page.update()

    def set_hand_click(container: ft.Container, target: str, pressed: bool):
        with state_lock:
            device_state[target]["trigger"] = 1.0 if pressed else 0.0
            send_device_pose(target)
        container.bgcolor = ft.Colors.RED if pressed else ft.Colors.SURFACE_CONTAINER_HIGHEST
        status_text.value = f"{DEVICE_CONFIGS[target]['label']}: {'CLICK' if pressed else 'RELEASE'}"
        page.update()

    def set_hand_menu(container: ft.Container, target: str, pressed: bool):
        with state_lock:
            device_state[target]["menu"] = 1 if pressed else 0
            send_device_pose(target)
        container.bgcolor = ft.Colors.PURPLE if pressed else ft.Colors.SURFACE_CONTAINER_HIGHEST
        status_text.value = f"{DEVICE_CONFIGS[target]['label']}: {'MENU' if pressed else 'MENU RELEASE'}"
        page.update()

    def set_hand_grip(container: ft.Container, target: str, pressed: bool):
        with state_lock:
            device_state[target]["grip"] = 1 if pressed else 0
            send_device_pose(target)
        container.bgcolor = ft.Colors.TEAL if pressed else ft.Colors.SURFACE_CONTAINER_HIGHEST
        status_text.value = f"{DEVICE_CONFIGS[target]['label']}: {'GRIP' if pressed else 'GRIP RELEASE'}"
        page.update()

    def test_connection(_=None):
        conn_status.value = "Testing..."
        conn_status.color = ft.Colors.AMBER
        page.update()

        def do_ping():
            ok_names = []
            max_rtt = 0.0
            for target in ("LEFT_HAND", "HMD", "RIGHT_HAND"):
                cfg = DEVICE_CONFIGS[target]
                try:
                    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as ping_sock:
                        ping_sock.settimeout(0.4)
                        t0 = time.perf_counter()
                        ping_sock.sendto(b"PING", (HOST, cfg["port"]))
                        data, _ = ping_sock.recvfrom(16)
                        rtt_ms = (time.perf_counter() - t0) * 1000.0
                        if data == b"PONG":
                            ok_names.append(cfg["short"])
                            max_rtt = max(max_rtt, rtt_ms)
                except (socket.timeout, OSError):
                    pass

            if len(ok_names) == 3:
                conn_status.value = f"All connected! ({'/'.join(ok_names)} in {max_rtt:.1f} ms)"
                conn_status.color = ft.Colors.GREEN
            elif ok_names:
                conn_status.value = f"Partial: {'/'.join(ok_names)} responded ({max_rtt:.1f} ms)"
                conn_status.color = ft.Colors.AMBER
            else:
                conn_status.value = "Connection failed (no response on UDP 9997-9999)"
                conn_status.color = ft.Colors.RED
            page.update()

        threading.Thread(target=do_ping, daemon=True).start()

    def update_loop():
        dt = 1.0 / 60.0
        while running:
            # Poll keyboard state (only when window is focused)
            new_kb: set[tuple[str, str]] = set()
            if window_focused:
                for vk, target, action in KEY_BINDINGS:
                    if is_vk_down(vk):
                        new_kb.add((target, action))

            ui_dirty = False
            with state_lock:
                if new_kb != kb_held:
                    changed_keys = kb_held ^ new_kb
                    kb_held.clear()
                    kb_held.update(new_kb)
                    for key in changed_keys:
                        if key in pad_boxes:
                            box, idle_color, active_color = pad_boxes[key]
                            is_active = key in mouse_held or key in kb_held
                            box.bgcolor = active_color if is_active else idle_color
                            ui_dirty = True

                active_keys = mouse_held | kb_held
                for target in DEVICE_CONFIGS:
                    is_hmd_off = (target == "HMD" and hmd_offset_mode)
                    st = hmd_offset if is_hmd_off else device_state[target]
                    changed = False

                    # Big D-pad: rotation (yaw / pitch)
                    rot_speed = device_state[target]["rot_speed"]
                    if (target, "ROT_LEFT") in active_keys:
                        st["yaw"] = min(180.0, st["yaw"] + rot_speed * dt) if is_hmd_off else (st["yaw"] + rot_speed * dt)
                        changed = True
                    if (target, "ROT_RIGHT") in active_keys:
                        st["yaw"] = max(-180.0, st["yaw"] - rot_speed * dt) if is_hmd_off else (st["yaw"] - rot_speed * dt)
                        changed = True
                    if (target, "ROT_UP") in active_keys:
                        st["pitch"] = min(85.0, st["pitch"] + rot_speed * dt)
                        changed = True
                    if (target, "ROT_DOWN") in active_keys:
                        st["pitch"] = max(-85.0, st["pitch"] - rot_speed * dt)
                        changed = True

                    # Mini D-pad: horizontal position (X left/right, Z forward/backward)
                    if (target, "MOVE_FWD") in active_keys:
                        st["pz"] = max(-2.5, st["pz"] - MOVE_SPEED_M_PER_SEC * dt)
                        changed = True
                    if (target, "MOVE_BACK") in active_keys:
                        st["pz"] = min(2.5, st["pz"] + MOVE_SPEED_M_PER_SEC * dt)
                        changed = True
                    if (target, "MOVE_LEFT") in active_keys:
                        st["px"] = max(-2.0, st["px"] - MOVE_SPEED_M_PER_SEC * dt)
                        changed = True
                    if (target, "MOVE_RIGHT") in active_keys:
                        st["px"] = min(2.0, st["px"] + MOVE_SPEED_M_PER_SEC * dt)
                        changed = True

                    # Dedicated side controls: vertical position (Y up/down)
                    if (target, "MOVE_UP") in active_keys:
                        y_max = 1.5 if is_hmd_off else 3.0
                        st["py"] = min(y_max, st["py"] + MOVE_SPEED_M_PER_SEC * dt)
                        changed = True
                    if (target, "MOVE_DOWN") in active_keys:
                        y_min = -1.5 if is_hmd_off else 0.1
                        st["py"] = max(y_min, st["py"] - MOVE_SPEED_M_PER_SEC * dt)
                        changed = True

                    if changed:
                        if is_hmd_off:
                            send_hmd_offset()
                            hmd_offset_readout.value = format_hmd_offset()
                            ui_dirty = True
                        else:
                            send_device_pose(target)

            if ui_dirty:
                try:
                    page.update()
                except Exception:
                    pass
            time.sleep(dt)

    threading.Thread(target=update_loop, daemon=True).start()

    def on_press(container: ft.Container, target: str, action: str, active_color):
        with state_lock:
            mouse_held.add((target, action))
        container.bgcolor = active_color
        prefix = "HMD Offset" if (target == "HMD" and hmd_offset_mode) else DEVICE_CONFIGS[target]["label"]
        status_text.value = f"{prefix}: {action}"
        page.update()

    def on_release(container: ft.Container, target: str, action: str, idle_color):
        with state_lock:
            mouse_held.discard((target, action))
            is_hmd_off = (target == "HMD" and hmd_offset_mode)
            st = hmd_offset if is_hmd_off else device_state[target]
            px, py, pz, yaw, pitch = st["px"], st["py"], st["pz"], st["yaw"], st["pitch"]
            still_kb = (target, action) in kb_held
        if not still_kb:
            container.bgcolor = idle_color
        prefix = "HMD Offset" if is_hmd_off else DEVICE_CONFIGS[target]["label"]
        status_text.value = (
            f"{prefix} — "
            f"Pos({px:+.2f}, {py:+.2f}, {pz:+.2f})  Rot(Yaw {yaw:+.1f}°, Pitch {pitch:+.1f}°)"
        )
        page.update()

    def make_pad_button(
        icon,
        target: str,
        action: str,
        size: int,
        icon_size: int,
        radius: int,
        idle_color,
        active_color,
        kind: str = "big",
    ) -> ft.GestureDetector:
        icon_ctrl = ft.Icon(icon, size=icon_size)
        box = ft.Container(
            content=icon_ctrl,
            width=size,
            height=size,
            border_radius=radius,
            bgcolor=idle_color,
            alignment=ft.Alignment(0, 0),
            tooltip=f"{DEVICE_CONFIGS[target]['label']} {action}",
        )
        pad_boxes[(target, action)] = (box, idle_color, active_color)
        responsive_pads.append((box, icon_ctrl, kind))
        return ft.GestureDetector(
            content=box,
            mouse_cursor=ft.MouseCursor.CLICK,
            on_tap_down=lambda _: on_press(box, target, action, active_color),
            on_tap_up=lambda _: on_release(box, target, action, idle_color),
            on_tap_cancel=lambda _: on_release(box, target, action, idle_color),
        )

    def make_mini_dpad(target: str) -> ft.Container:
        mini_idle = ft.Colors.SURFACE_CONTAINER
        mini_active = ft.Colors.BLUE
        m_fwd = make_pad_button(ft.Icons.KEYBOARD_ARROW_UP, target, "MOVE_FWD", 24, 15, 6, mini_idle, mini_active, "mini")
        m_left = make_pad_button(ft.Icons.KEYBOARD_ARROW_LEFT, target, "MOVE_LEFT", 24, 15, 6, mini_idle, mini_active, "mini")
        m_right = make_pad_button(ft.Icons.KEYBOARD_ARROW_RIGHT, target, "MOVE_RIGHT", 24, 15, 6, mini_idle, mini_active, "mini")
        m_back = make_pad_button(ft.Icons.KEYBOARD_ARROW_DOWN, target, "MOVE_BACK", 24, 15, 6, mini_idle, mini_active, "mini")

        center_box = ft.Container(width=24, height=24)
        mini_dpad_centers.append(center_box)

        container = ft.Container(
            width=76,
            height=76,
            alignment=ft.Alignment(0, 0),
            content=ft.Column(
                controls=[
                    ft.Row([m_fwd], alignment=ft.MainAxisAlignment.CENTER),
                    ft.Row(
                        [m_left, center_box, m_right],
                        alignment=ft.MainAxisAlignment.CENTER,
                        spacing=2,
                    ),
                    ft.Row([m_back], alignment=ft.MainAxisAlignment.CENTER),
                ],
                horizontal_alignment=ft.CrossAxisAlignment.CENTER,
                alignment=ft.MainAxisAlignment.CENTER,
                spacing=2,
            ),
        )
        mini_dpad_containers.append(container)
        return container

    def make_dpad(target: str) -> ft.Column:
        cfg = DEVICE_CONFIGS[target]
        big_idle = ft.Colors.SURFACE_CONTAINER_HIGHEST
        big_active = ft.Colors.GREEN
        vert_active = ft.Colors.ORANGE

        btn_up = make_pad_button(ft.Icons.ARROW_UPWARD, target, "ROT_UP", 44, 22, 10, big_idle, big_active, "big")
        btn_left = make_pad_button(ft.Icons.ARROW_BACK, target, "ROT_LEFT", 44, 22, 10, big_idle, big_active, "big")
        btn_right = make_pad_button(ft.Icons.ARROW_FORWARD, target, "ROT_RIGHT", 44, 22, 10, big_idle, big_active, "big")
        btn_down = make_pad_button(ft.Icons.ARROW_DOWNWARD, target, "ROT_DOWN", 44, 22, 10, big_idle, big_active, "big")
        mini_dpad = make_mini_dpad(target)

        btn_y_up = make_pad_button(ft.Icons.KEYBOARD_DOUBLE_ARROW_UP, target, "MOVE_UP", 34, 18, 8, big_idle, vert_active, "vert")
        btn_y_down = make_pad_button(ft.Icons.KEYBOARD_DOUBLE_ARROW_DOWN, target, "MOVE_DOWN", 34, 18, 8, big_idle, vert_active, "vert")
        vertical_strip = ft.Column(
            controls=[
                ft.Text("Y", size=11, weight=ft.FontWeight.BOLD, color=ft.Colors.GREY),
                btn_y_up,
                btn_y_down,
            ],
            horizontal_alignment=ft.CrossAxisAlignment.CENTER,
            alignment=ft.MainAxisAlignment.CENTER,
            spacing=6,
        )

        dpad_block = ft.Column(
            controls=[
                ft.Row([btn_up], alignment=ft.MainAxisAlignment.CENTER),
                ft.Row(
                    [btn_left, mini_dpad, btn_right],
                    alignment=ft.MainAxisAlignment.CENTER,
                    vertical_alignment=ft.CrossAxisAlignment.CENTER,
                    spacing=4,
                ),
                ft.Row([btn_down], alignment=ft.MainAxisAlignment.CENTER),
            ],
            horizontal_alignment=ft.CrossAxisAlignment.CENTER,
            spacing=4,
        )

        reset_btn = make_responsive_button(
            f"Reset {cfg['short']}",
            icon=ft.Icons.REFRESH,
            tooltip=f"Reset {cfg['label']}",
            on_click=lambda _, t=target: reset_device(t),
        )["holder"]

        action_rows: list[ft.Control] = [reset_btn]
        if target in ("LEFT_HAND", "RIGHT_HAND"):
            click_icon = ft.Icon(ft.Icons.TOUCH_APP, size=16)
            click_label = ft.Text("Click", size=13, weight=ft.FontWeight.W_500)
            click_box = ft.Container(
                content=ft.Row(
                    controls=[click_icon, click_label],
                    alignment=ft.MainAxisAlignment.CENTER,
                    vertical_alignment=ft.CrossAxisAlignment.CENTER,
                    spacing=4,
                    tight=True,
                ),
                padding=ft.Padding.symmetric(horizontal=12, vertical=8),
                border_radius=18,
                bgcolor=big_idle,
                tooltip=f"Hold to click {cfg['label']} trigger",
            )
            hand_pill_buttons.append((click_box, click_icon, click_label))
            click_btn = ft.GestureDetector(
                content=click_box,
                mouse_cursor=ft.MouseCursor.CLICK,
                on_tap_down=lambda _, b=click_box, t=target: set_hand_click(b, t, True),
                on_tap_up=lambda _, b=click_box, t=target: set_hand_click(b, t, False),
                on_tap_cancel=lambda _, b=click_box, t=target: set_hand_click(b, t, False),
            )

            menu_icon = ft.Icon(ft.Icons.MENU, size=16)
            menu_label = ft.Text("Menu", size=13, weight=ft.FontWeight.W_500)
            menu_box = ft.Container(
                content=ft.Row(
                    controls=[menu_icon, menu_label],
                    alignment=ft.MainAxisAlignment.CENTER,
                    vertical_alignment=ft.CrossAxisAlignment.CENTER,
                    spacing=4,
                    tight=True,
                ),
                padding=ft.Padding.symmetric(horizontal=12, vertical=8),
                border_radius=18,
                bgcolor=big_idle,
                tooltip=f"Hold to press {cfg['label']} Menu/Select button",
            )
            hand_pill_buttons.append((menu_box, menu_icon, menu_label))
            menu_btn = ft.GestureDetector(
                content=menu_box,
                mouse_cursor=ft.MouseCursor.CLICK,
                on_tap_down=lambda _, b=menu_box, t=target: set_hand_menu(b, t, True),
                on_tap_up=lambda _, b=menu_box, t=target: set_hand_menu(b, t, False),
                on_tap_cancel=lambda _, b=menu_box, t=target: set_hand_menu(b, t, False),
            )

            grip_icon = ft.Icon(ft.Icons.PAN_TOOL, size=15)
            grip_label = ft.Text("Grip", size=12, weight=ft.FontWeight.W_500)
            grip_box = ft.Container(
                content=ft.Row(
                    controls=[grip_icon, grip_label],
                    alignment=ft.MainAxisAlignment.CENTER,
                    vertical_alignment=ft.CrossAxisAlignment.CENTER,
                    spacing=4,
                    tight=True,
                ),
                padding=ft.Padding.symmetric(horizontal=10, vertical=8),
                border_radius=18,
                bgcolor=big_idle,
                tooltip=f"Hold to press {cfg['label']} Grip button",
            )
            hand_pill_buttons.append((grip_box, grip_icon, grip_label))
            grip_btn = ft.GestureDetector(
                content=grip_box,
                mouse_cursor=ft.MouseCursor.CLICK,
                on_tap_down=lambda _, b=grip_box, t=target: set_hand_grip(b, t, True),
                on_tap_up=lambda _, b=grip_box, t=target: set_hand_grip(b, t, False),
                on_tap_cancel=lambda _, b=grip_box, t=target: set_hand_grip(b, t, False),
            )

            speed_label = ft.Text(f"Swing: {int(ROT_SPEED_DEG_PER_SEC)}°/s", size=12, color=ft.Colors.GREY)

            def on_speed_change(e, t=target, lbl=speed_label):
                if is_any_arrow_down():
                    with state_lock:
                        e.control.value = device_state[t]["rot_speed"]
                    e.control.update()
                    return
                val = float(e.control.value)
                with state_lock:
                    device_state[t]["rot_speed"] = val
                lbl.value = f"Swing: {int(val)}°/s"
                page.update()

            speed_slider = ft.Slider(
                min=30,
                max=450,
                divisions=14,
                value=ROT_SPEED_DEG_PER_SEC,
                width=200,
                label="{value}°/s",
                on_change=on_speed_change,
            )
            speed_sliders.append(speed_slider)

            action_rows.append(
                ft.Row(
                    controls=[click_btn, menu_btn, grip_btn],
                    alignment=ft.MainAxisAlignment.CENTER,
                    vertical_alignment=ft.CrossAxisAlignment.CENTER,
                    spacing=6,
                )
            )
            action_rows.append(
                ft.Column(
                    controls=[speed_label, speed_slider],
                    horizontal_alignment=ft.CrossAxisAlignment.CENTER,
                    spacing=0,
                )
            )
        elif target == "HMD":
            def on_hmd_offset_toggle(e):
                nonlocal hmd_offset_mode
                with state_lock:
                    hmd_offset_mode = bool(e.control.value)
                if hmd_offset_mode:
                    hmd_title_text.value = "HMD (Offset)"
                    hmd_title_text.color = ft.Colors.AMBER
                    hmd_offset_readout.color = ft.Colors.AMBER
                    status_text.value = "HMD Offset Mode ON — D-pad adjusts HMD offset"
                else:
                    hmd_title_text.value = "HMD"
                    hmd_title_text.color = None
                    hmd_offset_readout.color = ft.Colors.GREY
                    status_text.value = "HMD Offset Mode OFF — D-pad returned to normal HMD control"
                page.update()

            hmd_offset_switch = ft.Switch(
                value=False,
                tooltip="Toggle ON to adjust HMD offset with D-pad, then toggle OFF to return to normal",
                on_change=on_hmd_offset_toggle,
            )
            action_rows.append(
                ft.Row(
                    controls=[
                        ft.Text("Offset", size=12, weight=ft.FontWeight.W_500),
                        hmd_offset_switch,
                    ],
                    alignment=ft.MainAxisAlignment.CENTER,
                    vertical_alignment=ft.CrossAxisAlignment.CENTER,
                    spacing=6,
                )
            )
            action_rows.append(hmd_offset_readout)

            hmd_speed_label = ft.Text(f"Head Speed: {hmd_cam_speed:.1f}x", size=12, color=ft.Colors.GREY)

            def on_hmd_cam_speed_change(e, lbl=hmd_speed_label):
                nonlocal hmd_cam_speed
                if is_any_arrow_down():
                    with state_lock:
                        e.control.value = hmd_cam_speed
                    e.control.update()
                    return
                val = round(float(e.control.value), 1)
                with state_lock:
                    hmd_cam_speed = val
                lbl.value = f"Head Speed: {val:.1f}x"
                page.update()

            hmd_speed_slider = ft.Slider(
                min=0.5,
                max=3.0,
                divisions=25,
                value=hmd_cam_speed,
                width=200,
                label="{value}x",
                on_change=on_hmd_cam_speed_change,
            )
            speed_sliders.append(hmd_speed_slider)
            action_rows.append(
                ft.Column(
                    controls=[hmd_speed_label, hmd_speed_slider],
                    horizontal_alignment=ft.CrossAxisAlignment.CENTER,
                    spacing=0,
                )
            )

        title_ctrl = hmd_title_text if target == "HMD" else ft.Text(cfg["label"], size=14, weight=ft.FontWeight.BOLD)
        title_texts.append(title_ctrl)

        return ft.Column(
            controls=[
                title_ctrl,
                ft.Container(height=4),
                ft.Row(
                    controls=[dpad_block, vertical_strip],
                    alignment=ft.MainAxisAlignment.CENTER,
                    vertical_alignment=ft.CrossAxisAlignment.CENTER,
                    spacing=8,
                ),
                ft.Container(height=8),
                *action_rows,
            ],
            horizontal_alignment=ft.CrossAxisAlignment.CENTER,
            spacing=6,
        )

    left_hand_dpad = make_dpad("LEFT_HAND")
    hmd_dpad = make_dpad("HMD")
    right_hand_dpad = make_dpad("RIGHT_HAND")

    # Camera Hand / Wrist / Tip Pose Tracking (pops into native cv2 window when activated)
    CV2_WINDOW_NAME = "OpenVR Camera Hand Tracker (Esc/Q/X to stop)"
    camera_running = False
    camera_thread: threading.Thread | None = None
    track_mode = "hand_center"
    track_left_enabled = True
    track_hmd_enabled = True
    track_right_enabled = True
    requested_delegate = "cpu"
    delegate_dirty = False

    cam_status = ft.Text("Camera off", size=12, color=ft.Colors.GREY)
    cam_left_xyz = ft.Text("L: --", size=11, color=ft.Colors.CYAN)
    cam_hmd_xy = ft.Text("H: --", size=11, color=ft.Colors.GREEN)
    cam_right_xyz = ft.Text("R: --", size=11, color=ft.Colors.ORANGE)

    def safe_update(ctrl):
        try:
            ctrl.update()
        except Exception:
            pass

    def camera_loop():
        nonlocal camera_running, delegate_dirty
        cap = None
        landmarker = None
        cv2_window_open = False

        frame_cond = threading.Condition()
        latest_frame = None
        latest_frame_id = 0
        grab_running = True

        def grab_loop():
            nonlocal latest_frame, latest_frame_id
            while running and camera_running and grab_running:
                ok, frm = cap.read()
                if not ok:
                    time.sleep(0.005)
                    continue
                with frame_cond:
                    latest_frame = frm
                    latest_frame_id += 1
                    frame_cond.notify()

        def close_cv2_window():
            nonlocal cv2_window_open
            if cv2_window_open:
                try:
                    cv2.destroyWindow(CV2_WINDOW_NAME)
                    cv2.waitKey(1)
                except Exception:
                    pass
                cv2_window_open = False

        try:
            cam_status.value = f"Loading model ({requested_delegate.upper()})..."
            cam_status.color = ft.Colors.AMBER
            safe_update(cam_status)

            model_path = pose_tracker.ensure_model("lite")
            active_delegate = requested_delegate
            delegate_dirty = False
            landmarker, active_delegate, note = pose_tracker.create_pose_landmarker_with_fallback(
                model_path=model_path,
                running_mode=pose_tracker.vision.RunningMode.VIDEO,
                num_poses=1,
                delegate=active_delegate,
            )

            cap = pose_tracker.open_camera(0, width=640, height=480, fps=30)

            grab_thread = threading.Thread(target=grab_loop, daemon=True)
            grab_thread.start()

            if note:
                cam_status.value = note
                cam_status.color = ft.Colors.AMBER
            else:
                cam_status.value = f"Tracking active [{active_delegate.upper()}]"
                cam_status.color = ft.Colors.GREEN
            safe_update(cam_status)

            start_t = time.monotonic()
            last_ts_ms = -1
            processed_id = 0
            last_hud_push = 0.0
            fps = 0.0
            prev_t = start_t

            while running and camera_running:
                # Hot-swap CPU/GPU delegate without closing the webcam
                if delegate_dirty:
                    delegate_dirty = False
                    target_del = requested_delegate
                    cam_status.value = f"Switching to {target_del.upper()}..."
                    cam_status.color = ft.Colors.AMBER
                    safe_update(cam_status)
                    try:
                        landmarker.close()
                    except Exception:
                        pass
                    landmarker, active_delegate, note = pose_tracker.create_pose_landmarker_with_fallback(
                        model_path=model_path,
                        running_mode=pose_tracker.vision.RunningMode.VIDEO,
                        num_poses=1,
                        delegate=target_del,
                    )
                    start_t = time.monotonic()
                    last_ts_ms = -1
                    if note:
                        cam_status.value = note
                        cam_status.color = ft.Colors.AMBER
                    else:
                        cam_status.value = f"Tracking active [{active_delegate.upper()}]"
                        cam_status.color = ft.Colors.GREEN
                    safe_update(cam_status)

                # Wait for a fresh frame from the capture thread (drops stale frames)
                with frame_cond:
                    if latest_frame_id == processed_id:
                        frame_cond.wait(timeout=0.05)
                    if latest_frame_id == processed_id or latest_frame is None:
                        continue
                    frame = latest_frame
                    processed_id = latest_frame_id

                now = time.monotonic()
                dt = now - prev_t
                if dt > 0:
                    fps = 0.85 * fps + 0.15 * (1.0 / dt) if fps > 0 else (1.0 / dt)
                prev_t = now

                ts_ms = int((now - start_t) * 1000)
                if ts_ms <= last_ts_ms:
                    ts_ms = last_ts_ms + 1
                last_ts_ms = ts_ms

                # Downscale to 320x240 for fast MediaPipe inference (internal input is 256x256)
                infer_frame = cv2.resize(frame, (320, 240), interpolation=cv2.INTER_LINEAR)
                result = pose_tracker.detect_pose_from_frame(landmarker, infer_frame, timestamp_ms=ts_ms)

                mode_now = track_mode
                l_data = pose_tracker.extract_hand_xyz(result, "LEFT_HAND", mode=mode_now) if track_left_enabled else None
                h_data = pose_tracker.extract_head_xy(result) if track_hmd_enabled else None
                r_data = pose_tracker.extract_hand_xyz(result, "RIGHT_HAND", mode=mode_now) if track_right_enabled else None

                l_text = "L: --"
                h_text = "H: --"
                r_text = "R: --"

                with state_lock:
                    if l_data is not None:
                        (lx, ly, lz), _ = l_data
                        st = device_state["LEFT_HAND"]
                        st["px"] += CAMERA_SMOOTH_ALPHA * (lx - st["px"])
                        st["py"] += CAMERA_SMOOTH_ALPHA * (ly - st["py"])
                        st["pz"] += CAMERA_SMOOTH_ALPHA * (lz - st["pz"])
                        send_hand_pos("LEFT_HAND")
                        l_text = f"L: ({st['px']:+.2f},{st['py']:+.2f},{st['pz']:+.2f})"

                    if h_data is not None:
                        (hx, hy), _ = h_data
                        st = device_state["HMD"]
                        # Scale HMD X/Y displacement around neutral head center (0.0, 1.60)
                        base_x, base_y, _ = DEVICE_CONFIGS["HMD"]["default_pos"]
                        gain = hmd_cam_speed
                        target_hx = max(-2.0, min(2.0, base_x + (hx - base_x) * gain))
                        target_hy = max(0.2, min(3.0, base_y + (hy - base_y) * gain))
                        # Move HMD left/right (X) and up/down (Y) only; keep Z (back/forth) unchanged
                        st["px"] += CAMERA_SMOOTH_ALPHA * (target_hx - st["px"])
                        st["py"] += CAMERA_SMOOTH_ALPHA * (target_hy - st["py"])
                        send_hand_pos("HMD")
                        h_text = f"H: ({st['px']:+.2f},{st['py']:+.2f})"

                    if r_data is not None:
                        (rx, ry, rz), _ = r_data
                        st = device_state["RIGHT_HAND"]
                        st["px"] += CAMERA_SMOOTH_ALPHA * (rx - st["px"])
                        st["py"] += CAMERA_SMOOTH_ALPHA * (ry - st["py"])
                        st["pz"] += CAMERA_SMOOTH_ALPHA * (rz - st["pz"])
                        send_hand_pos("RIGHT_HAND")
                        r_text = f"R: ({st['px']:+.2f},{st['py']:+.2f},{st['pz']:+.2f})"

                annotated = pose_tracker.draw_pose_landmarks(frame, result)
                h, w = annotated.shape[:2]
                if l_data is not None:
                    _, (lu, lv) = l_data
                    cv2.circle(annotated, (int(lu * w), int(lv * h)), 10, (255, 255, 0), 2)
                if h_data is not None:
                    _, (hu, hv) = h_data
                    cv2.circle(annotated, (int(hu * w), int(hv * h)), 10, (0, 255, 0), 2)
                if r_data is not None:
                    _, (ru, rv) = r_data
                    cv2.circle(annotated, (int(ru * w), int(rv * h)), 10, (0, 165, 255), 2)

                # Mirror preview for natural feedback after drawing landmarks
                preview = cv2.flip(annotated, 1)

                hud = f"FPS:{fps:.0f} | {active_delegate.upper()} | {l_text} | {h_text} | {r_text}"
                cv2.putText(
                    preview,
                    hud,
                    (10, 26),
                    cv2.FONT_HERSHEY_SIMPLEX,
                    0.55,
                    (0, 255, 0),
                    2,
                    cv2.LINE_AA,
                )
                cv2.imshow(CV2_WINDOW_NAME, preview)
                cv2_window_open = True
                key = cv2.waitKey(1) & 0xFF
                try:
                    win_visible = cv2.getWindowProperty(CV2_WINDOW_NAME, cv2.WND_PROP_VISIBLE)
                except Exception:
                    win_visible = 0
                if key in (ord("q"), 27) or win_visible < 1:
                    camera_running = False
                    break

                if (now - last_hud_push) >= 0.1:
                    last_hud_push = now
                    cam_left_xyz.value = l_text
                    cam_hmd_xy.value = h_text
                    cam_right_xyz.value = r_text
                    if not note:
                        cam_status.value = f"Tracking [{active_delegate.upper()}] • {fps:.0f} FPS"
                        cam_status.color = ft.Colors.GREEN
                        safe_update(cam_status)
                    safe_update(cam_left_xyz)
                    safe_update(cam_hmd_xy)
                    safe_update(cam_right_xyz)
        except Exception as err:
            cam_status.value = f"Camera error: {err}"
            cam_status.color = ft.Colors.RED
            safe_update(cam_status)
        finally:
            grab_running = False
            close_cv2_window()
            if cap is not None:
                cap.release()
            if landmarker is not None:
                landmarker.close()
            camera_running = False
            if running:
                set_cam_btn_state(False)
                if cam_status.color != ft.Colors.RED:
                    cam_status.value = "Camera off"
                    cam_status.color = ft.Colors.GREY
                    safe_update(cam_status)
                cam_left_xyz.value = "L: --"
                cam_hmd_xy.value = "H: --"
                cam_right_xyz.value = "R: --"
                safe_update(cam_left_xyz)
                safe_update(cam_hmd_xy)
                safe_update(cam_right_xyz)

    def set_cam_btn_state(active: bool):
        label = "Stop Camera" if active else "Start Camera"
        icon = ft.Icons.VIDEOCAM_OFF if active else ft.Icons.VIDEOCAM
        cam_btn_entry["full"].content = label
        cam_btn_entry["full"].icon = icon
        cam_btn_entry["full"].tooltip = label
        cam_btn_entry["icon"].icon = icon
        cam_btn_entry["icon"].tooltip = label
        safe_update(cam_btn_entry["full"])
        safe_update(cam_btn_entry["icon"])

    def toggle_camera(_=None):
        nonlocal camera_running, camera_thread
        if camera_running:
            camera_running = False
            set_cam_btn_state(False)
            cam_status.value = "Stopping..."
            cam_status.color = ft.Colors.AMBER
            page.update()
        else:
            camera_running = True
            set_cam_btn_state(True)
            camera_thread = threading.Thread(target=camera_loop, daemon=True)
            camera_thread.start()
            page.update()

    cam_btn_entry = make_responsive_button("Start Camera", icon=ft.Icons.VIDEOCAM, tooltip="Start Camera", on_click=toggle_camera)
    cam_toggle_btn = cam_btn_entry["holder"]

    def on_delegate_change(e):
        nonlocal requested_delegate, delegate_dirty
        requested_delegate = "gpu" if e.control.value else "cpu"
        delegate_label.value = requested_delegate.upper()
        safe_update(delegate_label)
        if camera_running:
            delegate_dirty = True

    delegate_label = ft.Text("CPU", size=12, weight=ft.FontWeight.BOLD)
    gpu_switch = ft.Switch(
        value=False,
        tooltip="Toggle MediaPipe CPU / GPU delegate",
        on_change=on_delegate_change,
    )

    def on_mode_select(e):
        nonlocal track_mode
        if e.control.value:
            track_mode = e.control.value

    mode_dropdown = ft.Dropdown(
        label="XYZ Source",
        value=track_mode,
        width=185,
        dense=True,
        options=[
            ft.dropdown.Option(key=k, text=v)
            for k, v in pose_tracker.HAND_TRACKING_MODES.items()
        ],
        on_select=on_mode_select,
    )

    def on_track_left_change(e):
        nonlocal track_left_enabled
        track_left_enabled = bool(e.control.value)

    def on_track_hmd_change(e):
        nonlocal track_hmd_enabled
        track_hmd_enabled = bool(e.control.value)

    def on_track_right_change(e):
        nonlocal track_right_enabled
        track_right_enabled = bool(e.control.value)

    track_targets_row = ft.Row(
        controls=[
            ft.Checkbox(label="L", value=True, on_change=on_track_left_change),
            ft.Checkbox(label="H", value=True, on_change=on_track_hmd_change),
            ft.Checkbox(label="R", value=True, on_change=on_track_right_change),
        ],
        vertical_alignment=ft.CrossAxisAlignment.CENTER,
        spacing=6,
        tight=True,
    )

    cam_controls_row = ft.Row(
        controls=[
            cam_toggle_btn,
            mode_dropdown,
            track_targets_row,
            ft.Row(
                controls=[
                    delegate_label,
                    gpu_switch,
                ],
                vertical_alignment=ft.CrossAxisAlignment.CENTER,
                spacing=4,
                tight=True,
            ),
        ],
        alignment=ft.MainAxisAlignment.CENTER,
        vertical_alignment=ft.CrossAxisAlignment.CENTER,
        spacing=10,
        wrap=True,
        run_spacing=8,
    )
    cam_hud_row = ft.Row(
        controls=[cam_status, cam_left_xyz, cam_hmd_xy, cam_right_xyz],
        alignment=ft.MainAxisAlignment.CENTER,
        vertical_alignment=ft.CrossAxisAlignment.CENTER,
        spacing=12,
        wrap=True,
        run_spacing=4,
    )
    camera_controls_bar = ft.Column(
        controls=[
            cam_controls_row,
            cam_hud_row,
        ],
        horizontal_alignment=ft.CrossAxisAlignment.CENTER,
        spacing=6,
    )

    def on_window_event(e):
        nonlocal running, window_focused, camera_running
        if e.data == "focus":
            window_focused = True
        elif e.data == "blur":
            window_focused = False
        elif e.data == "close":
            camera_running = False
            running = False
            sock.close()

    page.window.on_event = on_window_event

    wlan_status = ft.Text("Checking...", size=12, color=ft.Colors.GREY)
    wlan_applying = False
    admin_mode_enabled = running_as_admin
    last_wlan_state: object = object()

    def apply_wlan_ui(actual: bool | None):
        if actual is not None:
            wlan_switch.value = actual
            wlan_status.value = "auto-config: ON" if actual else "auto-config: OFF (low-jitter)"
            wlan_status.color = ft.Colors.GREY if actual else ft.Colors.GREEN
        else:
            wlan_status.value = "Wi-Fi interface N/A"
            wlan_status.color = ft.Colors.GREY
        safe_update(wlan_switch)
        safe_update(wlan_status)

    def sync_wlan_switch_access():
        wlan_switch.disabled = (not admin_mode_enabled) or wlan_applying
        wlan_switch.tooltip = (
            "Toggle Wi-Fi auto-config via simulator/script/*.cmd"
            if admin_mode_enabled
            else "Enable Admin Mode to toggle Wi-Fi auto-config (read-only auto-tracking)"
        )
        safe_update(wlan_switch)

    def on_admin_toggle(e):
        nonlocal admin_mode_enabled, running, camera_running
        desired = bool(e.control.value)
        if desired and not running_as_admin:
            admin_switch.disabled = True
            status_text.value = "Requesting Administrator elevation..."
            safe_update(admin_switch)
            safe_update(status_text)

            def do_elevate():
                nonlocal running, camera_running
                if relaunch_as_admin():
                    camera_running = False
                    running = False
                    try:
                        sock.close()
                    except Exception:
                        pass
                    try:
                        page.run_task(page.window.close)
                    except Exception:
                        os._exit(0)
                else:
                    admin_switch.value = False
                    admin_switch.disabled = False
                    status_text.value = "Admin elevation canceled — Wi-Fi auto-config remains read-only"
                    safe_update(admin_switch)
                    safe_update(status_text)

            threading.Thread(target=do_elevate, daemon=True).start()
            return

        admin_mode_enabled = desired and running_as_admin
        sync_wlan_switch_access()
        status_text.value = (
            "Admin Mode ON - Wi-Fi auto-config script toggle unlocked"
            if admin_mode_enabled
            else "Admin Mode OFF - Wi-Fi auto-config toggle locked (auto-tracking only)"
        )
        safe_update(status_text)

    admin_switch = ft.Switch(
        value=running_as_admin,
        tooltip=(
            "Running as Administrator — toggle OFF to lock Wi-Fi auto-config script execution"
            if running_as_admin
            else "Toggle ON to relaunch simulator as Administrator and unlock Wi-Fi auto-config toggle"
        ),
        on_change=on_admin_toggle,
    )

    def on_wlan_toggle(e):
        nonlocal wlan_applying, last_wlan_state
        if not admin_mode_enabled:
            apply_wlan_ui(last_wlan_state if isinstance(last_wlan_state, bool) else None)
            return
        desired = bool(e.control.value)
        wlan_applying = True
        sync_wlan_switch_access()
        wlan_status.value = "Applying..."
        wlan_status.color = ft.Colors.AMBER
        safe_update(wlan_status)

        def do_apply():
            nonlocal wlan_applying, last_wlan_state
            try:
                ok, msg = set_wlan_autoconfig(desired, interface="Wi-Fi")
                actual = get_wlan_autoconfig_enabled("Wi-Fi")
                last_wlan_state = actual
                if actual is not None:
                    wlan_switch.value = actual
                else:
                    wlan_switch.value = desired if ok else (not desired)
                wlan_status.value = msg
                wlan_status.color = (
                    ft.Colors.GREEN if (ok and not desired) else (ft.Colors.GREY if ok else ft.Colors.RED)
                )
            finally:
                wlan_applying = False
                sync_wlan_switch_access()
                safe_update(wlan_status)

        threading.Thread(target=do_apply, daemon=True).start()

    wlan_switch = ft.Switch(
        value=True,
        disabled=not admin_mode_enabled,
        tooltip=(
            "Toggle Wi-Fi auto-config via simulator/script/*.cmd"
            if admin_mode_enabled
            else "Enable Admin Mode to toggle Wi-Fi auto-config (read-only auto-tracking)"
        ),
        on_change=on_wlan_toggle,
    )

    def wlan_poll_loop():
        nonlocal last_wlan_state
        while running:
            if not wlan_applying:
                actual = get_wlan_autoconfig_enabled("Wi-Fi")
                if not wlan_applying and actual != last_wlan_state:
                    last_wlan_state = actual
                    apply_wlan_ui(actual)
            for _ in range(8):
                if not running:
                    return
                time.sleep(0.25)

    threading.Thread(target=wlan_poll_loop, daemon=True).start()

    test_conn_btn = make_responsive_button(
        "Test connection",
        icon=ft.Icons.WIFI_TETHERING,
        tooltip="Test UDP connection to OpenVR driver",
        on_click=test_connection,
    )["holder"]

    admin_control_group = ft.Row(
        controls=[
            ft.Text("Admin", size=12, color=ft.Colors.AMBER if running_as_admin else None),
            admin_switch,
        ],
        vertical_alignment=ft.CrossAxisAlignment.CENTER,
        spacing=4,
        tight=True,
    )
    wlan_control_group = ft.Row(
        controls=[
            ft.Text("Wi-Fi auto-config", size=12),
            wlan_switch,
            wlan_status,
        ],
        vertical_alignment=ft.CrossAxisAlignment.CENTER,
        spacing=6,
        tight=True,
    )
    conn_control_group = ft.Row(
        controls=[test_conn_btn, conn_status],
        vertical_alignment=ft.CrossAxisAlignment.CENTER,
        spacing=6,
        tight=True,
    )

    drawer_override: bool | None = None
    last_layout_state: tuple | None = None

    def open_controls_drawer(_=None):
        page.run_task(page.show_end_drawer)

    def move_bottom_to_drawer(_=None):
        nonlocal drawer_override
        drawer_override = True
        apply_responsive_layout(force=True)
        page.run_task(page.show_end_drawer)

    def dock_drawer_to_bottom(_=None):
        nonlocal drawer_override
        drawer_override = False
        page.run_task(page.close_end_drawer)
        apply_responsive_layout(force=True)

    move_to_drawer_btn = ft.IconButton(
        icon=ft.Icons.MENU_OPEN,
        tooltip="Move bottom controls into side drawer",
        icon_size=18,
        on_click=move_bottom_to_drawer,
    )

    open_drawer_btn = make_responsive_button(
        "Controls",
        icon=ft.Icons.TUNE,
        tooltip="Open connection, Wi-Fi & camera drawer",
        on_click=open_controls_drawer,
    )["holder"]

    dock_from_bar_btn = ft.IconButton(
        icon=ft.Icons.VERTICAL_ALIGN_BOTTOM,
        tooltip="Dock controls back to bottom bar",
        icon_size=18,
        on_click=dock_drawer_to_bottom,
    )

    drawer_trigger_bar = ft.Row(
        controls=[open_drawer_btn, dock_from_bar_btn],
        alignment=ft.MainAxisAlignment.CENTER,
        vertical_alignment=ft.CrossAxisAlignment.CENTER,
        spacing=6,
        visible=False,
    )

    network_bar = ft.Row(
        controls=[
            conn_control_group,
            admin_control_group,
            wlan_control_group,
            move_to_drawer_btn,
        ],
        alignment=ft.MainAxisAlignment.CENTER,
        vertical_alignment=ft.CrossAxisAlignment.CENTER,
        spacing=12,
        wrap=True,
        run_spacing=8,
    )

    bottom_inline_host = ft.Column(
        controls=[
            ft.Divider(height=12),
            network_bar,
            ft.Divider(height=12),
            camera_controls_bar,
        ],
        horizontal_alignment=ft.CrossAxisAlignment.CENTER,
        spacing=4,
    )

    drawer_body = ft.Column(
        controls=[],
        horizontal_alignment=ft.CrossAxisAlignment.START,
        spacing=10,
        scroll=ft.ScrollMode.AUTO,
    )
    page.end_drawer = ft.NavigationDrawer(
        width=320,
        controls=[
            ft.Container(
                padding=ft.Padding.all(14),
                content=drawer_body,
            )
        ],
    )

    dpad_div_1 = ft.VerticalDivider(width=20)
    dpad_div_2 = ft.VerticalDivider(width=20)
    dpad_row = ft.Row(
        controls=[
            left_hand_dpad,
            dpad_div_1,
            hmd_dpad,
            dpad_div_2,
            right_hand_dpad,
        ],
        alignment=ft.MainAxisAlignment.CENTER,
        vertical_alignment=ft.CrossAxisAlignment.CENTER,
        spacing=8,
        run_spacing=12,
    )

    left_menu = ft.Column(
        controls=[
            dpad_row,
            ft.Container(height=8),
            status_text,
            drawer_trigger_bar,
            bottom_inline_host,
        ],
        horizontal_alignment=ft.CrossAxisAlignment.CENTER,
        alignment=ft.MainAxisAlignment.CENTER,
        spacing=4,
    )

    def apply_responsive_layout(width: float | None = None, height: float | None = None, force: bool = False):
        nonlocal last_layout_state
        w = float(width or page.width or page.window.width or 940)
        h = float(height or page.height or page.window.height or 680)

        if w < 560:
            tier = "mini"
        elif w < 820 or h < 580:
            tier = "compact"
        else:
            tier = "wide"

        auto_drawer = (w < 680) or (h < 560)
        use_drawer = auto_drawer if drawer_override is None else drawer_override

        state = (tier, use_drawer)
        if not force and state == last_layout_state:
            return
        last_layout_state = state

        if tier == "wide":
            big_sz, big_ic, big_r = 44, 22, 10
            mini_sz, mini_ic, mini_r, mini_box = 24, 15, 6, 76
            vert_sz, vert_ic, vert_r = 34, 18, 8
            slider_w = 200
            icon_only = False
            pill_pad = ft.Padding.symmetric(horizontal=12, vertical=8)
            pill_ic = 16
            wrap_dpads = False
            div_w = 20
            page.padding = 16
            status_text.size = 13
            title_sz = 14
            mode_dropdown.width = 185
        elif tier == "compact":
            big_sz, big_ic, big_r = 34, 18, 8
            mini_sz, mini_ic, mini_r, mini_box = 20, 13, 5, 64
            vert_sz, vert_ic, vert_r = 28, 15, 6
            slider_w = 140
            icon_only = True
            pill_pad = ft.Padding.symmetric(horizontal=8, vertical=6)
            pill_ic = 15
            wrap_dpads = False
            div_w = 8
            page.padding = 10
            status_text.size = 12
            title_sz = 13
            mode_dropdown.width = 150
        else:  # mini
            big_sz, big_ic, big_r = 28, 15, 6
            mini_sz, mini_ic, mini_r, mini_box = 17, 11, 4, 55
            vert_sz, vert_ic, vert_r = 24, 13, 5
            slider_w = 115
            icon_only = True
            pill_pad = ft.Padding.symmetric(horizontal=6, vertical=5)
            pill_ic = 14
            wrap_dpads = True
            div_w = 0
            page.padding = 6
            status_text.size = 11
            title_sz = 12
            mode_dropdown.width = 140

        for box, ic, kind in responsive_pads:
            if kind == "big":
                box.width, box.height, box.border_radius, ic.size = big_sz, big_sz, big_r, big_ic
            elif kind == "mini":
                box.width, box.height, box.border_radius, ic.size = mini_sz, mini_sz, mini_r, mini_ic
            else:
                box.width, box.height, box.border_radius, ic.size = vert_sz, vert_sz, vert_r, vert_ic

        for c in mini_dpad_containers:
            c.width, c.height = mini_box, mini_box
        for c in mini_dpad_centers:
            c.width, c.height = mini_sz, mini_sz
        for sl in speed_sliders:
            sl.width = slider_w
        for t in title_texts:
            t.size = title_sz

        for box, ic, lbl in hand_pill_buttons:
            lbl.visible = not icon_only
            box.padding = pill_pad
            ic.size = pill_ic

        for entry in responsive_buttons:
            entry["full"].visible = not icon_only
            entry["icon"].visible = icon_only

        dpad_row.wrap = wrap_dpads
        dpad_div_1.visible = not wrap_dpads
        dpad_div_2.visible = not wrap_dpads
        if not wrap_dpads:
            dpad_div_1.width = div_w
            dpad_div_2.width = div_w

        # Mount bottom controls either inline or inside the side drawer
        if use_drawer:
            bottom_inline_host.visible = False
            bottom_inline_host.controls.clear()
            network_bar.controls.clear()
            drawer_trigger_bar.visible = True
            cam_controls_row.alignment = ft.MainAxisAlignment.START
            cam_hud_row.alignment = ft.MainAxisAlignment.START
            camera_controls_bar.horizontal_alignment = ft.CrossAxisAlignment.START
            drawer_body.controls = [
                ft.Row(
                    controls=[
                        ft.Text("Controls", size=16, weight=ft.FontWeight.BOLD),
                        ft.IconButton(
                            icon=ft.Icons.VERTICAL_ALIGN_BOTTOM,
                            tooltip="Dock controls to bottom bar",
                            on_click=dock_drawer_to_bottom,
                        ),
                    ],
                    alignment=ft.MainAxisAlignment.SPACE_BETWEEN,
                    vertical_alignment=ft.CrossAxisAlignment.CENTER,
                ),
                ft.Divider(height=8),
                ft.Text("Connection & Wi-Fi", size=12, weight=ft.FontWeight.BOLD, color=ft.Colors.GREY),
                conn_control_group,
                admin_control_group,
                wlan_control_group,
                ft.Divider(height=12),
                ft.Text("Camera Tracking", size=12, weight=ft.FontWeight.BOLD, color=ft.Colors.GREY),
                camera_controls_bar,
            ]
        else:
            drawer_body.controls.clear()
            drawer_trigger_bar.visible = False
            cam_controls_row.alignment = ft.MainAxisAlignment.CENTER
            cam_hud_row.alignment = ft.MainAxisAlignment.CENTER
            camera_controls_bar.horizontal_alignment = ft.CrossAxisAlignment.CENTER
            network_bar.controls = [
                conn_control_group,
                admin_control_group,
                wlan_control_group,
                move_to_drawer_btn,
            ]
            bottom_inline_host.controls = [
                ft.Divider(height=12),
                network_bar,
                ft.Divider(height=12),
                camera_controls_bar,
            ]
            bottom_inline_host.visible = True

        try:
            page.update()
        except Exception:
            pass

    def on_page_resize(e):
        apply_responsive_layout(e.width, e.height)

    page.on_resize = on_page_resize
    page.add(left_menu)
    apply_responsive_layout(page.window.width, page.window.height, force=True)

if __name__ == "__main__":
    if hasattr(ft, "run"):
        ft.run(main)
    else:
        ft.app(target=main)