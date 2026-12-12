#pragma once

#include <openvr_driver.h>
#include <winsock2.h>
#include "UdpPosePacket.h"

class RightHandTrackerDriver : public vr::ITrackedDeviceServerDriver {
private:
	uint32_t device_id_ = vr::k_unTrackedDeviceIndexInvalid;
	vr::VRInputComponentHandle_t trigger_handle_ = vr::k_ulInvalidInputComponentHandle;
	vr::VRInputComponentHandle_t trigger_click_handle_ = vr::k_ulInvalidInputComponentHandle;
	vr::VRInputComponentHandle_t menu_click_handle_ = vr::k_ulInvalidInputComponentHandle;
	vr::VRInputComponentHandle_t grip_click_handle_ = vr::k_ulInvalidInputComponentHandle;

	double pos_[3] = { 0.25, 1.10, -0.35 };
	double height_offset_y_ = 0.0;
	vr::HmdQuaternion_t rot_ = { 1.0, 0.0, 0.0, 0.0 };
	float trigger_value_ = 0.0f;
	bool menu_pressed_ = false;
	bool grip_pressed_ = false;

	SOCKET sock_ = INVALID_SOCKET;
	bool wsa_active_ = false;

public:
	vr::EVRInitError Activate(uint32_t unObjectId) override;
	void Deactivate() override;
	void EnterStandby() override;
	void* GetComponent(const char* pchComponentNameAndVersion) override;
	void DebugRequest(const char* pchRequest, char* pchResponseBuffer, uint32_t unResponseBufferSize) override;
	vr::DriverPose_t GetPose() override;
	void RunFrame();
};
