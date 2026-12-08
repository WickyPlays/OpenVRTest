import argparse
import os
import socket
import struct
import sys
import time
import urllib.request

import cv2
import numpy as np

_SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
_REMOVED_PATHS = [p for p in sys.path if os.path.abspath(p or ".") == _SCRIPT_DIR]
for _p in _REMOVED_PATHS:
    sys.path.remove(_p)

import mediapipe as mp
from mediapipe.tasks import python
from mediapipe.tasks.python import vision

for _p in _REMOVED_PATHS:
    sys.path.append(_p)

MODEL_URLS = {
    "lite": "https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_lite/float16/latest/pose_landmarker_lite.task",
    "full": "https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_full/float16/latest/pose_landmarker_full.task",
    "heavy": "https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_heavy/float16/latest/pose_landmarker_heavy.task",
}

UDP_HOST = "127.0.0.1"
PORT_LEFT_HAND = 9997
PORT_RIGHT_HAND = 9998
PORT_HMD = 9999

HAND_TRACKING_MODES = {
    "hand_center": "Hand Center (Wrist + Tips)",
    "wrist": "Wrist",
    "index_tip": "Hand Tip (Index)",
}

_HAND_LANDMARK_IDS = {
    "LEFT_HAND": {
        "wrist": (vision.PoseLandmark.LEFT_WRIST,),
        "index_tip": (vision.PoseLandmark.LEFT_INDEX,),
        "hand_center": (
            vision.PoseLandmark.LEFT_WRIST,
            vision.PoseLandmark.LEFT_INDEX,
            vision.PoseLandmark.LEFT_PINKY,
            vision.PoseLandmark.LEFT_THUMB,
        ),
    },
    "RIGHT_HAND": {
        "wrist": (vision.PoseLandmark.RIGHT_WRIST,),
        "index_tip": (vision.PoseLandmark.RIGHT_INDEX,),
        "hand_center": (
            vision.PoseLandmark.RIGHT_WRIST,
            vision.PoseLandmark.RIGHT_INDEX,
            vision.PoseLandmark.RIGHT_PINKY,
            vision.PoseLandmark.RIGHT_THUMB,
        ),
    },
}


def extract_hand_xyz(
    result: vision.PoseLandmarkerResult,
    hand: str,
    mode: str = "hand_center",
    min_visibility: float = 0.5,
) -> tuple[tuple[float, float, float], tuple[float, float]] | None:
    """
    Extract OpenVR (px, py, pz) and normalized 2D (u, v) for LEFT_HAND or RIGHT_HAND
    from MediaPipe PoseLandmarkerResult using wrist, hand tip, or hand center.
    Returns ((px, py, pz), (u, v)) or None if not visible.
    """
    if not result.pose_world_landmarks or not result.pose_landmarks:
        return None
    if hand not in _HAND_LANDMARK_IDS:
        return None

    ids = _HAND_LANDMARK_IDS[hand].get(mode, _HAND_LANDMARK_IDS[hand]["hand_center"])
    world = result.pose_world_landmarks[0]
    norm = result.pose_landmarks[0]

    w_pts = []
    n_pts = []
    for idx in ids:
        w_lm = world[idx]
        n_lm = norm[idx]
        vis = getattr(w_lm, "visibility", 1.0)
        if vis is None or vis >= min_visibility:
            w_pts.append(w_lm)
            n_pts.append(n_lm)

    if not w_pts:
        return None

    wx = sum(p.x for p in w_pts) / len(w_pts)
    wy = sum(p.y for p in w_pts) / len(w_pts)
    wz = sum(p.z for p in w_pts) / len(w_pts)

    # MediaPipe world coords (unflipped camera): +X = person's left, +Y = down, +Z = away from camera
    # OpenVR world coords: +X = right, +Y = up (hip ~1.0m), -Z = forward
    px = max(-2.0, min(2.0, -wx))
    py = max(0.1, min(3.0, 1.0 - wy))
    pz = max(-2.5, min(2.5, wz))

    u = sum(p.x for p in n_pts) / len(n_pts)
    v = sum(p.y for p in n_pts) / len(n_pts)
    return (px, py, pz), (u, v)


_HEAD_LANDMARK_IDS = (
    vision.PoseLandmark.NOSE,
    vision.PoseLandmark.LEFT_EYE,
    vision.PoseLandmark.RIGHT_EYE,
    vision.PoseLandmark.LEFT_EAR,
    vision.PoseLandmark.RIGHT_EAR,
)

def extract_head_xy(
    result: vision.PoseLandmarkerResult,
    min_visibility: float = 0.5,
) -> tuple[tuple[float, float], tuple[float, float]] | None:
    if not result.pose_world_landmarks or not result.pose_landmarks:
        return None

    world = result.pose_world_landmarks[0]
    norm = result.pose_landmarks[0]

    w_pts = []
    n_pts = []
    for idx in _HEAD_LANDMARK_IDS:
        w_lm = world[idx]
        n_lm = norm[idx]
        vis = getattr(w_lm, "visibility", 1.0)
        if vis is None or vis >= min_visibility:
            w_pts.append(w_lm)
            n_pts.append(n_lm)

    if not w_pts:
        return None

    wx = sum(p.x for p in w_pts) / len(w_pts)
    wy = sum(p.y for p in w_pts) / len(w_pts)

    px = max(-2.0, min(2.0, -wx))
    py = max(0.2, min(3.0, 1.0 - wy))

    u = sum(p.x for p in n_pts) / len(n_pts)
    v = sum(p.y for p in n_pts) / len(n_pts)
    return (px, py), (u, v)

def ensure_model(variant: str = "lite", custom_path: str | None = None) -> str:
    if custom_path:
        if not os.path.isfile(custom_path):
            raise FileNotFoundError(f"Model file not found: {custom_path}")
        return custom_path

    if variant not in MODEL_URLS:
        raise ValueError(f"Unknown model variant '{variant}'. Choose from: {', '.join(MODEL_URLS)}")

    models_dir = os.path.join(_SCRIPT_DIR, "models")
    os.makedirs(models_dir, exist_ok=True)
    model_path = os.path.join(models_dir, f"pose_landmarker_{variant}.task")

    if not os.path.isfile(model_path):
        url = MODEL_URLS[variant]
        print(f"Downloading MediaPipe Pose Landmarker ({variant}) to {model_path}...")
        urllib.request.urlretrieve(url, model_path)
        print("Download complete.")

    return model_path

def open_camera(source: int | str, width: int = 640, height: int = 480, fps: int = 30) -> cv2.VideoCapture:
    cap = None
    if os.name == "nt" and isinstance(source, int):
        cap = cv2.VideoCapture(source, cv2.CAP_DSHOW)
        if not cap.isOpened():
            cap.release()
            cap = None
    if cap is None:
        cap = cv2.VideoCapture(source)
    if not cap.isOpened():
        raise RuntimeError(f"Could not open video source: {source}")

    if isinstance(source, int):
        cap.set(cv2.CAP_PROP_FOURCC, cv2.VideoWriter_fourcc(*"MJPG"))
        cap.set(cv2.CAP_PROP_FRAME_WIDTH, width)
        cap.set(cv2.CAP_PROP_FRAME_HEIGHT, height)
        cap.set(cv2.CAP_PROP_FPS, fps)
        cap.set(cv2.CAP_PROP_BUFFERSIZE, 1)
    return cap


def create_pose_landmarker(
    model_path: str,
    running_mode: vision.RunningMode = vision.RunningMode.VIDEO,
    num_poses: int = 1,
    min_detection_confidence: float = 0.5,
    min_presence_confidence: float = 0.5,
    min_tracking_confidence: float = 0.5,
    delegate: str = "cpu",
) -> vision.PoseLandmarker:
    mp_delegate = (
        python.BaseOptions.Delegate.GPU
        if delegate.lower() == "gpu"
        else python.BaseOptions.Delegate.CPU
    )
    options = vision.PoseLandmarkerOptions(
        base_options=python.BaseOptions(model_asset_path=model_path, delegate=mp_delegate),
        running_mode=running_mode,
        num_poses=num_poses,
        min_pose_detection_confidence=min_detection_confidence,
        min_pose_presence_confidence=min_presence_confidence,
        min_tracking_confidence=min_tracking_confidence,
    )
    return vision.PoseLandmarker.create_from_options(options)


def create_pose_landmarker_with_fallback(
    model_path: str,
    running_mode: vision.RunningMode = vision.RunningMode.VIDEO,
    num_poses: int = 1,
    delegate: str = "cpu",
) -> tuple[vision.PoseLandmarker, str, str | None]:
    requested = delegate.lower()
    if requested == "gpu":
        try:
            lm = create_pose_landmarker(
                model_path=model_path,
                running_mode=running_mode,
                num_poses=num_poses,
                delegate="gpu",
            )
            return lm, "gpu", None
        except Exception as err:
            lm = create_pose_landmarker(
                model_path=model_path,
                running_mode=running_mode,
                num_poses=num_poses,
                delegate="cpu",
            )
            return lm, "cpu", f"GPU unavailable ({type(err).__name__}), using CPU"

    lm = create_pose_landmarker(
        model_path=model_path,
        running_mode=running_mode,
        num_poses=num_poses,
        delegate="cpu",
    )
    return lm, "cpu", None

def detect_pose_from_frame(
    pose_landmarker: vision.PoseLandmarker,
    bgr_frame: np.ndarray,
    timestamp_ms: int | None = None,
) -> vision.PoseLandmarkerResult:
    rgb_frame = cv2.cvtColor(bgr_frame, cv2.COLOR_BGR2RGB)
    mp_image = mp.Image(image_format=mp.ImageFormat.SRGB, data=rgb_frame)
    if timestamp_ms is not None:
        return pose_landmarker.detect_for_video(mp_image, timestamp_ms)
    return pose_landmarker.detect(mp_image)

def detect_from_opencv_frame(pose_landmarker: vision.PoseLandmarker, path: str) -> vision.PoseLandmarkerResult:
    bgr_frame = cv2.imread(path)
    if bgr_frame is None:
        raise ValueError(f"Could not decode image: {path}")
    return detect_pose_from_frame(pose_landmarker, bgr_frame)

def draw_pose_landmarks(
    bgr_frame: np.ndarray,
    result: vision.PoseLandmarkerResult,
) -> np.ndarray:
    annotated = bgr_frame.copy()
    if not result.pose_landmarks:
        return annotated

    pose_style = vision.drawing_styles.get_default_pose_landmarks_style()
    for landmarks in result.pose_landmarks:
        vision.drawing_utils.draw_landmarks(
            image=annotated,
            landmark_list=landmarks,
            connections=vision.PoseLandmarksConnections.POSE_LANDMARKS,
            landmark_drawing_spec=pose_style,
        )
    return annotated

def send_pose_udp(sock: socket.socket, host: str, result: vision.PoseLandmarkerResult) -> None:
    if not result.pose_world_landmarks:
        return

    world = result.pose_world_landmarks[0]
    nose = world[vision.PoseLandmark.NOSE]
    left_wrist = world[vision.PoseLandmark.LEFT_WRIST]
    right_wrist = world[vision.PoseLandmark.RIGHT_WRIST]

    # MediaPipe world coords: origin at hip midpoint, +X left, +Y down, +Z away from camera
    # OpenVR world coords: +X right, +Y up, -Z forward; offset hip height ~1.0m
    def to_openvr(lm) -> tuple[float, float, float]:
        return (-lm.x, 1.0 - lm.y, lm.z)

    hx, hy, hz = to_openvr(nose)
    lx, ly, lz = to_openvr(left_wrist)
    rx, ry, rz = to_openvr(right_wrist)

    # Position-only 12-byte packets so MediaPipe never overwrites HMD or hand gyro rotation
    # HMD uses left/right (X) and up/down (Y) only; Z stays fixed at 0.0
    hmd_pkt = struct.pack("<fff", hx, hy, 0.0)
    left_pkt = struct.pack("<fff", lx, ly, lz)
    right_pkt = struct.pack("<fff", rx, ry, rz)

    try:
        sock.sendto(hmd_pkt, (host, PORT_HMD))
        sock.sendto(left_pkt, (host, PORT_LEFT_HAND))
        sock.sendto(right_pkt, (host, PORT_RIGHT_HAND))
    except OSError:
        pass

def run_image(model_path: str, image_path: str, num_poses: int, delegate: str = "cpu") -> None:
    bgr_frame = cv2.imread(image_path)
    if bgr_frame is None:
        raise ValueError(f"Could not decode image: {image_path}")

    landmarker, active_delegate, note = create_pose_landmarker_with_fallback(
        model_path, vision.RunningMode.IMAGE, num_poses=num_poses, delegate=delegate
    )
    if note:
        print(note)
    with landmarker:
        result = detect_pose_from_frame(landmarker, bgr_frame)

    print(f"Detected {len(result.pose_landmarks)} pose(s) in {image_path} [{active_delegate.upper()}]")
    annotated = draw_pose_landmarks(bgr_frame, result)
    cv2.imshow("MediaPipe Pose Detection", annotated)
    print("Press any key in the image window to close.")
    cv2.waitKey(0)
    cv2.destroyAllWindows()


def run_stream(
    model_path: str,
    source: int | str,
    num_poses: int,
    flip: bool,
    enable_udp: bool,
    udp_host: str,
    delegate: str = "cpu",
) -> None:
    cap = open_camera(source)

    udp_sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM) if enable_udp else None
    window_name = "MediaPipe Pose Detection (q/Esc to quit)"

    start_time = time.monotonic()
    last_ts_ms = -1
    prev_frame_time = start_time
    fps = 0.0

    landmarker, active_delegate, note = create_pose_landmarker_with_fallback(
        model_path, vision.RunningMode.VIDEO, num_poses=num_poses, delegate=delegate
    )
    if note:
        print(note)

    try:
        with landmarker:
            while True:
                ok, frame = cap.read()
                if not ok:
                    break

                if flip and isinstance(source, int):
                    frame = cv2.flip(frame, 1)

                now = time.monotonic()
                dt = now - prev_frame_time
                if dt > 0:
                    fps = 0.9 * fps + 0.1 * (1.0 / dt) if fps > 0 else (1.0 / dt)
                prev_frame_time = now

                ts_ms = int((now - start_time) * 1000)
                if ts_ms <= last_ts_ms:
                    ts_ms = last_ts_ms + 1
                last_ts_ms = ts_ms

                result = detect_pose_from_frame(landmarker, frame, timestamp_ms=ts_ms)
                annotated = draw_pose_landmarks(frame, result)

                if udp_sock is not None:
                    send_pose_udp(udp_sock, udp_host, result)

                pose_count = len(result.pose_landmarks)
                hud = f"FPS: {fps:.1f} | Poses: {pose_count}" + (" | UDP ON" if enable_udp else "")
                cv2.putText(
                    annotated,
                    hud,
                    (12, 30),
                    cv2.FONT_HERSHEY_SIMPLEX,
                    0.75,
                    (0, 255, 0) if pose_count > 0 else (0, 165, 255),
                    2,
                    cv2.LINE_AA,
                )

                cv2.imshow(window_name, annotated)
                key = cv2.waitKey(1) & 0xFF
                if key in (ord("q"), 27):
                    break
    finally:
        cap.release()
        cv2.destroyAllWindows()
        if udp_sock is not None:
            udp_sock.close()

def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="OpenCV + MediaPipe Pose Detection")
    parser.add_argument("--camera", type=int, default=0, help="Webcam index (default: 0)")
    parser.add_argument("--image", type=str, default=None, help="Path to an image file")
    parser.add_argument("--video", type=str, default=None, help="Path to a video file")
    parser.add_argument(
        "--model",
        choices=("lite", "full", "heavy"),
        default="lite",
        help="MediaPipe Pose Landmarker model variant (default: lite)",
    )
    parser.add_argument("--model-path", type=str, default=None, help="Custom .task model file path")
    parser.add_argument(
        "--delegate",
        choices=("cpu", "gpu"),
        default="cpu",
        help="MediaPipe inference delegate (default: cpu)",
    )
    parser.add_argument("--num-poses", type=int, default=1, help="Max poses to detect (default: 1)")
    parser.add_argument("--no-flip", action="store_true", help="Disable horizontal mirror on webcam")
    parser.add_argument("--udp", action="store_true", help="Stream HMD/hand world positions via UDP")
    parser.add_argument("--host", type=str, default=UDP_HOST, help=f"UDP target host (default: {UDP_HOST})")
    return parser.parse_args()


def main() -> None:
    args = parse_args()
    model_path = ensure_model(variant=args.model, custom_path=args.model_path)

    if args.image:
        run_image(model_path, args.image, args.num_poses, delegate=args.delegate)
    elif args.video:
        run_stream(
            model_path, args.video, args.num_poses,
            flip=False, enable_udp=args.udp, udp_host=args.host, delegate=args.delegate,
        )
    else:
        run_stream(
            model_path, args.camera, args.num_poses,
            flip=not args.no_flip, enable_udp=args.udp, udp_host=args.host, delegate=args.delegate,
        )

if __name__ == "__main__":
    main()
