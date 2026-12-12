#include "RightHandTrackerDriver.h"

#include <cstring>

using namespace vr;

static constexpr u_short kRightHandUdpPort = 9998;

EVRInitError RightHandTrackerDriver::Activate(uint32_t unObjectId) {
	device_id_ = unObjectId;
	PropertyContainerHandle_t props = VRProperties()->TrackedDeviceToPropertyContainer(device_id_);

	VRProperties()->SetInt32Property(props, Prop_ControllerRoleHint_Int32, TrackedControllerRole_RightHand);
	VRProperties()->SetStringProperty(props, Prop_ControllerType_String, "vive_controller");
	VRProperties()->SetStringProperty(props, Prop_RenderModelName_String, "vr_controller_vive_1_5");
	VRProperties()->SetStringProperty(props, Prop_InputProfilePath_String, "{htc}/input/vive_controller_profile.json");

	VRDriverInput()->CreateScalarComponent(
		props, "/input/trigger/value", &trigger_handle_,
		VRScalarType_Absolute, VRScalarUnits_NormalizedOneSided
	);
	VRDriverInput()->CreateBooleanComponent(props, "/input/trigger/click", &trigger_click_handle_);
	VRDriverInput()->CreateBooleanComponent(props, "/input/application_menu/click", &menu_click_handle_);
	VRDriverInput()->CreateBooleanComponent(props, "/input/grip/click", &grip_click_handle_);

	// Start non-blocking UDP listener for right hand pose
	WSADATA wsa_data{};
	if (WSAStartup(MAKEWORD(2, 2), &wsa_data) == 0) {
		wsa_active_ = true;
		sock_ = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
		if (sock_ != INVALID_SOCKET) {
			sockaddr_in socketAddr{};
			socketAddr.sin_family = AF_INET;
			socketAddr.sin_port = htons(kRightHandUdpPort);
			socketAddr.sin_addr.s_addr = INADDR_ANY;

			if (bind(sock_, reinterpret_cast<sockaddr*>(&socketAddr), sizeof(socketAddr)) == 0) {
				u_long non_blocking = 1;
				ioctlsocket(sock_, FIONBIO, &non_blocking);
			}
			else {
				closesocket(sock_);
				sock_ = INVALID_SOCKET;
			}
		}
	}

	return VRInitError_None;
}

void RightHandTrackerDriver::Deactivate() {
	if (sock_ != INVALID_SOCKET) {
		closesocket(sock_);
		sock_ = INVALID_SOCKET;
	}
	if (wsa_active_) {
		WSACleanup();
		wsa_active_ = false;
	}
	device_id_ = k_unTrackedDeviceIndexInvalid;
}

void RightHandTrackerDriver::EnterStandby() {}

void* RightHandTrackerDriver::GetComponent(const char*) {
	return nullptr;
}

void RightHandTrackerDriver::DebugRequest(const char*, char* pchResponseBuffer, uint32_t unResponseBufferSize) {
	if (unResponseBufferSize >= 1) {
		pchResponseBuffer[0] = 0;
	}
}

DriverPose_t RightHandTrackerDriver::GetPose() {
	DriverPose_t pose{};
	pose.poseIsValid = true;
	pose.result = TrackingResult_Running_OK;
	pose.deviceIsConnected = true;

	pose.qWorldFromDriverRotation = { 1.0, 0.0, 0.0, 0.0 };
	pose.qDriverFromHeadRotation = { 1.0, 0.0, 0.0, 0.0 };

	pose.vecPosition[0] = pos_[0];
	pose.vecPosition[1] = pos_[1] + height_offset_y_;
	pose.vecPosition[2] = pos_[2];
	pose.qRotation = rot_;
	return pose;
}

void RightHandTrackerDriver::RunFrame() {
	if (device_id_ == k_unTrackedDeviceIndexInvalid) return;

	if (sock_ != INVALID_SOCKET) {
		char buf[64];
		sockaddr_in sender{};
		while (true) {
			int sender_len = sizeof(sender);
			int received = recvfrom(sock_, buf, sizeof(buf), 0, reinterpret_cast<sockaddr*>(&sender), &sender_len);
			if (received <= 0) break;

			if (received == 4 && memcmp(buf, "PING", 4) == 0) {
				sendto(sock_, "PONG", 4, 0, reinterpret_cast<sockaddr*>(&sender), sender_len);
			}
			else if (received == sizeof(HeightOffsetPacket) && memcmp(buf, "YOFF", 4) == 0) {
				HeightOffsetPacket pkt{};
				memcpy(&pkt, buf, sizeof(HeightOffsetPacket));
				height_offset_y_ = pkt.dy;
			}
			else if (received == sizeof(HandPosePacket)) {
				HandPosePacket pkt{};
				memcpy(&pkt, buf, sizeof(HandPosePacket));
				pos_[0] = pkt.px;
				pos_[1] = pkt.py;
				pos_[2] = pkt.pz;
				rot_ = { pkt.qw, pkt.qx, pkt.qy, pkt.qz };
				trigger_value_ = pkt.trigger;
				menu_pressed_ = (pkt.menu != 0);
				grip_pressed_ = (pkt.grip != 0);
			}
			else if (received == sizeof(HandRotInputPacket)) {
				HandRotInputPacket pkt{};
				memcpy(&pkt, buf, sizeof(HandRotInputPacket));
				rot_ = { pkt.qw, pkt.qx, pkt.qy, pkt.qz };
				trigger_value_ = pkt.trigger;
				menu_pressed_ = (pkt.menu != 0);
				grip_pressed_ = (pkt.grip != 0);
			}
			else if (received == sizeof(HandPosPacket)) {
				HandPosPacket pkt{};
				memcpy(&pkt, buf, sizeof(HandPosPacket));
				pos_[0] = pkt.px;
				pos_[1] = pkt.py;
				pos_[2] = pkt.pz;
			}
			else if (received == sizeof(DevicePosePacket)) {
				DevicePosePacket pkt{};
				memcpy(&pkt, buf, sizeof(DevicePosePacket));
				pos_[0] = pkt.px;
				pos_[1] = pkt.py;
				pos_[2] = pkt.pz;
				rot_ = { pkt.qw, pkt.qx, pkt.qy, pkt.qz };
			}
		}
	}

	VRServerDriverHost()->TrackedDevicePoseUpdated(device_id_, GetPose(), sizeof(DriverPose_t));
	VRDriverInput()->UpdateScalarComponent(trigger_handle_, trigger_value_, 0.0);
	VRDriverInput()->UpdateBooleanComponent(trigger_click_handle_, trigger_value_ > 0.5f, 0.0);
	VRDriverInput()->UpdateBooleanComponent(menu_click_handle_, menu_pressed_, 0.0);
	VRDriverInput()->UpdateBooleanComponent(grip_click_handle_, grip_pressed_, 0.0);
}
