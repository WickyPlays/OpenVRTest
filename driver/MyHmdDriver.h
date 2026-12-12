#pragma once

#include <chrono>
#include <openvr_driver.h>
#include <winsock2.h>
#include <string>
#include "UdpPosePacket.h"
#include <d3d11_1.h>
#include <dxgi.h>
#include <wrl/client.h>
#include "H264Encoder.h"
#include "TcpVideoServer.h"

class MyHmdDriver : public vr::ITrackedDeviceServerDriver, public vr::IVRDisplayComponent, public vr::IVRVirtualDisplay {
private:
	uint32_t device_id = vr::k_unTrackedDeviceIndexInvalid;
	const std::string hi = "hello";
	double pos_[3] = { 0.0, 1.60, 0.0 };
	vr::HmdQuaternion_t rot_ = { 1.0, 0.0, 0.0, 0.0 };
	double offset_pos_[3] = { 0.0, 0.0, 0.0 };
	vr::HmdQuaternion_t offset_rot_ = { 1.0, 0.0, 0.0, 0.0 };
	double height_offset_y_ = 0.0;
	vr::VRInputComponentHandle_t proximity_handle = vr::k_ulInvalidInputComponentHandle;
	// Socket initializations
	SOCKET sock_ = INVALID_SOCKET;
	bool wsa_active = false;

	//Virtual display initialization
	double kRefreshRateHz = 60.0;
	std::chrono::steady_clock::time_point last_vsync_ = std::chrono::steady_clock::now();
	uint64_t frame_counter_ = 0;

	//D3D11 init
	Microsoft::WRL::ComPtr<ID3D11Device> d3d_device_;
	Microsoft::WRL::ComPtr<ID3D11DeviceContext> d3d_context_;
	Microsoft::WRL::ComPtr<ID3D11Texture2D> staging_tex_;
	uint32_t staging_width_ = 0;
	uint32_t staging_height_ = 0;
	DXGI_FORMAT staging_format_ = DXGI_FORMAT_UNKNOWN;

	//Encoder & TCP video stream
	H264Encoder encoder_;
	std::vector<uint8_t> encoded_frame_;
	TcpVideoServer video_server_;

public:
	vr::EVRInitError Activate(uint32_t unObjectId) override;
	void Deactivate() override;
	void EnterStandby() override;
	void* GetComponent(const char* pchComponentNameAndVersion) override;
	void DebugRequest(const char* pchRequest, char* pchResponseBuffer, uint32_t unResponseBufferSize) override;
	vr::DriverPose_t GetPose() override;
	void RunFrame();

	// Display initialization
	void GetWindowBounds(int32_t* pnX, int32_t* pnY, uint32_t* pnWidth, uint32_t* pnHeight) override;
	bool IsDisplayOnDesktop() override;
	bool IsDisplayRealDisplay() override;
	void GetRecommendedRenderTargetSize(uint32_t* pnWidth, uint32_t* pnHeight) override;
	void GetEyeOutputViewport(vr::EVREye eEye, uint32_t* pnX, uint32_t* pnY, uint32_t* pnWidth, uint32_t* pnHeight) override;
	void GetProjectionRaw(vr::EVREye eEye, float* pfLeft, float* pfRight, float* pfTop, float* pfBottom) override;
	vr::DistortionCoordinates_t ComputeDistortion(vr::EVREye eEye, float fU, float fV) override;
	bool ComputeInverseDistortion(vr::HmdVector2_t* pResult, vr::EVREye eEye, uint32_t unChannel, float fU, float fV) override;

	//Virtual display initialization
	void Present(const vr::PresentInfo_t* pPresentInfo, uint32_t unPresentInfoSize) override;
	void WaitForPresent() override;
	bool GetTimeSinceLastVsync(float* pfSecondsSinceLastVsync, uint64_t* pulFrameCounter) override;

	//D3D11 init
	bool InitD3D11();
	void ShutdownD3D11();
};
