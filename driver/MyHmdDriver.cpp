#include "MyHmdDriver.h"

#include <cmath>
#include <cstring>
#include <thread>
#include <chrono>
#include <cstdio>

using namespace vr;
using namespace std::chrono;

namespace {
HmdQuaternion_t MulQuat(const HmdQuaternion_t& a, const HmdQuaternion_t& b) {
	HmdQuaternion_t q{};
	q.w = a.w * b.w - a.x * b.x - a.y * b.y - a.z * b.z;
	q.x = a.w * b.x + a.x * b.w + a.y * b.z - a.z * b.y;
	q.y = a.w * b.y - a.x * b.z + a.y * b.w + a.z * b.x;
	q.z = a.w * b.z + a.x * b.y - a.y * b.x + a.z * b.w;
	const double len = std::sqrt(q.w * q.w + q.x * q.x + q.y * q.y + q.z * q.z);
	if (len > 1e-9) {
		q.w /= len;
		q.x /= len;
		q.y /= len;
		q.z /= len;
	} else {
		q = { 1.0, 0.0, 0.0, 0.0 };
	}
	return q;
}
}

EVRInitError MyHmdDriver::Activate(uint32_t unObjectId) {
	device_id = unObjectId;

	PropertyContainerHandle_t props = VRProperties()->TrackedDeviceToPropertyContainer(device_id);

	VRProperties()->SetFloatProperty(props, Prop_UserIpdMeters_Float, 0.065f);
	VRProperties()->SetFloatProperty(props, Prop_DisplayFrequency_Float, 90.0f);
	VRProperties()->SetFloatProperty(props, Prop_SecondsFromVsyncToPhotons_Float, 0.011f);
	VRProperties()->SetUint64Property(props, Prop_CurrentUniverseId_Uint64, 2);
	VRProperties()->SetBoolProperty(props, Prop_IsOnDesktop_Bool, false);
	VRProperties()->SetBoolProperty(props, Prop_DisplayDebugMode_Bool, true);

	// To wake HMD up
	VRProperties()->SetBoolProperty(props, Prop_ContainsProximitySensor_Bool, true);
	VRDriverInput()->CreateBooleanComponent(props, "/proximity", &proximity_handle);
	VRDriverInput()->UpdateBooleanComponent(proximity_handle, true, 0.0);

	// For virtual display
	VRProperties()->SetFloatProperty(props, Prop_DisplayFrequency_Float, static_cast<float>(kRefreshRateHz));
	VRProperties()->SetBoolProperty(props, Prop_IsOnDesktop_Bool, false);
	VRProperties()->SetBoolProperty(props, Prop_DisplayDebugMode_Bool, false);

	// Starting our UDP
	WSADATA wsa_data{};
	if (WSAStartup(MAKEWORD(2, 2), &wsa_data) == 0) {
		wsa_active = true;
		sock_ = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
		if (sock_ != INVALID_SOCKET) {
			sockaddr_in socketAddr{};
			socketAddr.sin_family = AF_INET;
			socketAddr.sin_port = htons(9999);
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

		video_server_.Start(9996);
	}

	InitD3D11();

	return VRInitError_None;
}

void MyHmdDriver::Deactivate() {
	ShutdownD3D11();
	video_server_.Stop();

	if (sock_ != INVALID_SOCKET) {
		closesocket(sock_);
		sock_ = INVALID_SOCKET;
	}

	if (wsa_active) {
		WSACleanup();
		wsa_active = false;
	}
	device_id = k_unTrackedDeviceIndexInvalid;
}

void MyHmdDriver::EnterStandby() {}

void* MyHmdDriver::GetComponent(const char* pchComponentNameAndVersion) {
	if (_stricmp(pchComponentNameAndVersion, IVRDisplayComponent_Version) == 0) {
		return static_cast<IVRDisplayComponent*>(this);
	}
	if (_stricmp(pchComponentNameAndVersion, IVRVirtualDisplay_Version) == 0) {
		return static_cast<IVRVirtualDisplay*>(this);
	}
	return nullptr;
}

void MyHmdDriver::DebugRequest(const char*, char* pchResponseBuffer, uint32_t unResponseBufferSize) {
	if (unResponseBufferSize >= 1) pchResponseBuffer[0] = 0;
}

DriverPose_t MyHmdDriver::GetPose() {
	DriverPose_t pose{};
	pose.poseIsValid = true;
	pose.result = TrackingResult_Running_OK;
	pose.deviceIsConnected = true;

	pose.qWorldFromDriverRotation = { 1.0, 0.0, 0.0, 0.0 };
	pose.qDriverFromHeadRotation = { 1.0, 0.0, 0.0, 0.0 };

	pose.vecPosition[0] = pos_[0] + offset_pos_[0];
	pose.vecPosition[1] = pos_[1] + offset_pos_[1] + height_offset_y_;
	pose.vecPosition[2] = pos_[2] + offset_pos_[2];
	pose.qRotation = MulQuat(offset_rot_, rot_);
	return pose;
}

void MyHmdDriver::RunFrame() {
	if (device_id == k_unTrackedDeviceIndexInvalid) return;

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
			else if (received == sizeof(HmdOffsetPacket) && memcmp(buf, "HOFF", 4) == 0) {
				HmdOffsetPacket pkt{};
				memcpy(&pkt, buf, sizeof(HmdOffsetPacket));
				offset_pos_[0] = pkt.ox;
				offset_pos_[1] = pkt.oy;
				offset_pos_[2] = pkt.oz;
				offset_rot_ = { pkt.qw, pkt.qx, pkt.qy, pkt.qz };
			}
			else if (received == sizeof(DevicePosePacket)) {
				DevicePosePacket pkt{};
				memcpy(&pkt, buf, sizeof(DevicePosePacket));
				pos_[0] = pkt.px;
				pos_[1] = pkt.py;
				pos_[2] = pkt.pz;
				rot_ = { pkt.qw, pkt.qx, pkt.qy, pkt.qz };
			}
			else if (received == sizeof(HmdRotPacket)) {
				HmdRotPacket pkt{};
				memcpy(&pkt, buf, sizeof(HmdRotPacket));
				rot_ = { pkt.qw, pkt.qx, pkt.qy, pkt.qz };
			}
			else if (received == sizeof(HandPosPacket)) {
				HandPosPacket pkt{};
				memcpy(&pkt, buf, sizeof(HandPosPacket));
				pos_[0] = pkt.px;
				pos_[1] = pkt.py;
				pos_[2] = pkt.pz;
			}
		}
	}

	VRServerDriverHost()->TrackedDevicePoseUpdated(device_id, GetPose(), sizeof(DriverPose_t));
}

void MyHmdDriver::GetWindowBounds(int32_t* pnX, int32_t* pnY, uint32_t* pnWidth, uint32_t* pnHeight) {
	*pnX = 0; *pnY = 0; *pnWidth = 1280; *pnHeight = 720;
}

bool MyHmdDriver::IsDisplayRealDisplay() {
	return false;
}

void MyHmdDriver::GetRecommendedRenderTargetSize(uint32_t* pnWidth, uint32_t* pnHeight) {
	*pnWidth = 640;
	*pnHeight = 720;
}

void MyHmdDriver::GetEyeOutputViewport(EVREye eEye, uint32_t* pnX, uint32_t* pnY, uint32_t* pnWidth, uint32_t* pnHeight) {
	*pnY = 0;
	*pnWidth = 640;
	*pnHeight = 720;
	*pnX = (eEye == Eye_Left) ? 0 : 640;
}

void MyHmdDriver::GetProjectionRaw(EVREye, float* pfLeft, float* pfRight, float* pfTop, float* pfBottom) {
	// Match 640:720 per-eye aspect ratio with ~90 deg vertical FOV
	constexpr float kEyeAspect = 640.0f / 720.0f;
	*pfLeft = -kEyeAspect;
	*pfRight = kEyeAspect;
	*pfTop = -1.0f;
	*pfBottom = 1.0f;
}

DistortionCoordinates_t MyHmdDriver::ComputeDistortion(EVREye eEye, float fU, float fV) {
	// Cardboard-style barrel pre-distortion with optical centers shifted slightly inward
	// so the two eyes sit close together with a narrow center gap (matching ~63mm IPD).
	constexpr float kZoom = 0.86f;
	constexpr float k1 = 0.20f;
	constexpr float k2 = 0.12f;

	const float center_u = (eEye == Eye_Left) ? 0.55f : 0.45f;
	const float x = (fU - center_u) * 2.0f;
	const float y = (fV - 0.5f) * 2.0f;
	const float r2 = x * x + y * y;
	const float scale = kZoom * (1.0f + k1 * r2 + k2 * r2 * r2);

	const float u = 0.5f + (x * scale) * 0.5f;
	const float v = 0.5f + (y * scale) * 0.5f;

	DistortionCoordinates_t coords{};
	coords.rfRed[0] = u;   coords.rfRed[1] = v;
	coords.rfGreen[0] = u; coords.rfGreen[1] = v;
	coords.rfBlue[0] = u;  coords.rfBlue[1] = v;
	return coords;
}

bool MyHmdDriver::ComputeInverseDistortion(HmdVector2_t* pResult, EVREye eEye, uint32_t, float fU, float fV) {
	constexpr float kZoom = 0.86f;
	constexpr float k1 = 0.20f;
	constexpr float k2 = 0.12f;

	const float center_u = (eEye == Eye_Left) ? 0.55f : 0.45f;
	const float target_x = (fU - 0.5f) * 2.0f;
	const float target_y = (fV - 0.5f) * 2.0f;

	float x = target_x / kZoom;
	float y = target_y / kZoom;
	for (int i = 0; i < 6; ++i) {
		const float r2 = x * x + y * y;
		const float scale = kZoom * (1.0f + k1 * r2 + k2 * r2 * r2);
		x = target_x / scale;
		y = target_y / scale;
	}

	pResult->v[0] = center_u + x * 0.5f;
	pResult->v[1] = 0.5f + y * 0.5f;
	return true;
}

bool MyHmdDriver::IsDisplayOnDesktop() {
	return false;
}

void MyHmdDriver::Present(const PresentInfo_t* pPresentInfo, uint32_t /*unPresentInfoSize*/) {
	if (!pPresentInfo || !d3d_device_ || !pPresentInfo->backbufferTextureHandle) return;

	// Skip GPU readback, BGRA->NV12 conversion, and H.264 encoding when no phone is connected
	if (!video_server_.PollHasClient()) return;

	HANDLE shared_handle = reinterpret_cast<HANDLE>(pPresentInfo->backbufferTextureHandle);
	Microsoft::WRL::ComPtr<ID3D11Texture2D> shared_tex;

	HRESULT hr = d3d_device_->OpenSharedResource(
		shared_handle,
		__uuidof(ID3D11Texture2D),
		reinterpret_cast<void**>(shared_tex.GetAddressOf())
	);

	// Fallback for NT shared handles
	if (FAILED(hr)) {
		Microsoft::WRL::ComPtr<ID3D11Device1> device1;
		if (SUCCEEDED(d3d_device_.As(&device1))) {
			hr = device1->OpenSharedResource1(
				shared_handle,
				__uuidof(ID3D11Texture2D),
				reinterpret_cast<void**>(shared_tex.GetAddressOf())
			);
		}
	}

	if (FAILED(hr) || !shared_tex) {
		if (frame_counter_ % 60 == 0) {
			VRDriverLog()->Log("[MyHmdDriver] No shared texture available\n");
		}
		return;
	}

	// Acquire keyed mutex if present
	Microsoft::WRL::ComPtr<IDXGIKeyedMutex> keyed_mutex;
	bool acquired = false;
	if (SUCCEEDED(shared_tex.As(&keyed_mutex))) {
		acquired = SUCCEEDED(keyed_mutex->AcquireSync(0, 10));
		if (!acquired) {
			return;
		}
	}

	D3D11_TEXTURE2D_DESC desc{};
	shared_tex->GetDesc(&desc);

	// Create/recreate staging texture & encoder when dimensions/format change
	if (!staging_tex_ ||
		staging_width_ != desc.Width ||
		staging_height_ != desc.Height ||
		staging_format_ != desc.Format) {

		staging_tex_.Reset();

		D3D11_TEXTURE2D_DESC staging_desc = desc;
		staging_desc.Usage = D3D11_USAGE_STAGING;
		staging_desc.BindFlags = 0;
		staging_desc.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
		staging_desc.MiscFlags = 0;

		if (SUCCEEDED(d3d_device_->CreateTexture2D(&staging_desc, nullptr, staging_tex_.GetAddressOf()))) {
			staging_width_ = desc.Width;
			staging_height_ = desc.Height;
			staging_format_ = desc.Format;
			encoder_.Init(desc.Width, desc.Height, static_cast<uint32_t>(kRefreshRateHz));
		}
	}

	if (staging_tex_) {
		d3d_context_->CopyResource(staging_tex_.Get(), shared_tex.Get());
	}

	// Release mutex ASAP so SteamVR isn't blocked while CPU maps & encodes
	if (acquired) {
		keyed_mutex->ReleaseSync(0);
	}

	if (staging_tex_) {
		D3D11_MAPPED_SUBRESOURCE mapped{};
		if (SUCCEEDED(d3d_context_->Map(staging_tex_.Get(), 0, D3D11_MAP_READ, 0, &mapped))) {
			const bool is_bgra = (desc.Format == DXGI_FORMAT_B8G8R8A8_UNORM ||
				desc.Format == DXGI_FORMAT_B8G8R8A8_UNORM_SRGB);
			const uint8_t* pixels = static_cast<const uint8_t*>(mapped.pData);

			// Encode EVERY frame (not just every 60th)
			if (encoder_.EncodeFrame(pixels, mapped.RowPitch, is_bgra, encoded_frame_)) {
				video_server_.SendFrame(encoded_frame_.data(), encoded_frame_.size());

				if (frame_counter_ % 60 == 0) {
					char msg[128];
					snprintf(msg, sizeof(msg), "[MyHmdDriver] Encoded H.264 frame: %zu bytes\n", encoded_frame_.size());
					VRDriverLog()->Log(msg);
				}
			}

			d3d_context_->Unmap(staging_tex_.Get(), 0);
		}
	}
}

void MyHmdDriver::WaitForPresent() {
	const auto frame_period = duration_cast<steady_clock::duration>(duration<double>(1.0 / kRefreshRateHz));
	auto next_vsync = last_vsync_ + frame_period;
	auto now = steady_clock::now();

	if (next_vsync > now) {
		std::this_thread::sleep_until(next_vsync);
		last_vsync_ = next_vsync;
	}
	else {
		last_vsync_ = now;
	}
	++frame_counter_;
}

bool MyHmdDriver::GetTimeSinceLastVsync(float* pfSecondsSinceLastVsync, uint64_t* pulFrameCounter) {
	auto now = std::chrono::steady_clock::now();
	*pfSecondsSinceLastVsync = std::chrono::duration<float>(now - last_vsync_).count();
	*pulFrameCounter = frame_counter_;
	return true;
}

bool MyHmdDriver::InitD3D11() {
	D3D_FEATURE_LEVEL feature_levels[] = {
		D3D_FEATURE_LEVEL_11_1,
		D3D_FEATURE_LEVEL_11_0
	};

	HRESULT hr = D3D11CreateDevice(
		nullptr, // Default GPU adapter
		D3D_DRIVER_TYPE_HARDWARE,
		nullptr,
		D3D11_CREATE_DEVICE_BGRA_SUPPORT,   // Required for DXGI/Media Foundation interop later
		feature_levels,
		ARRAYSIZE(feature_levels),
		D3D11_SDK_VERSION,
		d3d_device_.GetAddressOf(),
		nullptr,
		d3d_context_.GetAddressOf()
	);
	return SUCCEEDED(hr);
}

void MyHmdDriver::ShutdownD3D11() {
	staging_tex_.Reset();
	staging_width_ = 0;
	staging_height_ = 0;
	staging_format_ = DXGI_FORMAT_UNKNOWN;

	encoder_.Shutdown();

	d3d_context_.Reset();
	d3d_device_.Reset();
}