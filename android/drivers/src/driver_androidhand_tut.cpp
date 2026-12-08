#define WIN32_LEAN_AND_MEAN
#include <winsock2.h>
#include <ws2tcpip.h>
#include <openvr_driver.h>
#include <atomic>
#include <thread>
#include <cstring>

#pragma comment(lib, "ws2_32.lib")

using namespace vr;

struct SharedHandState {
    std::atomic<float> qx{0.0f}, qy{0.0f}, qz{0.0f}, qw{1.0f};
    std::atomic<float> trigger{0.0f};
};

static float SwapFloat(uint32_t netVal) {
    uint32_t hostVal = ntohl(netVal);
    float f;
    std::memcpy(&f, &hostVal, sizeof(float));
    return f;
}

class RightHandController : public ITrackedDeviceServerDriver {
public:
    explicit RightHandController(SharedHandState* state) : state_(state) {}

    EVRInitError Activate(uint32_t unObjectId) override {
        device_id_ = unObjectId;
        PropertyContainerHandle_t props = VRProperties()->TrackedDeviceToPropertyContainer(device_id_);

        // Lock this virtual device specifically to the RIGHT hand
        VRProperties()->SetInt32Property(props, Prop_ControllerRoleHint_Int32, TrackedControllerRole_RightHand);
        VRProperties()->SetStringProperty(props, Prop_RenderModelName_String, "vr_controller_vive_1_5");
        VRProperties()->SetStringProperty(props, Prop_InputProfilePath_String, "{htc}/input/vive_controller_profile.json");

        // Register virtual trigger input
        VRDriverInput()->CreateScalarComponent(
            props, "/input/trigger/value", &trigger_handle_,
            VRScalarType_Absolute, VRScalarUnits_NormalizedOneSided
        );
        VRDriverInput()->CreateBooleanComponent(props, "/input/trigger/click", &trigger_click_handle_);

        return VRInitError_None;
    }

    void Deactivate() override { device_id_ = k_unTrackedDeviceIndexInvalid; }
    void EnterStandby() override {}
    void* GetComponent(const char*) override { return nullptr; }
    void DebugRequest(const char*, char* pchResponseBuffer, uint32_t unResponseBufferSize) override {
        if (unResponseBufferSize >= 1) pchResponseBuffer[0] = 0;
    }

    DriverPose_t GetPose() override {
        DriverPose_t pose = {0};
        pose.poseIsValid = true;
        pose.result = TrackingResult_Running_OK;
        pose.deviceIsConnected = true;

        pose.qWorldFromDriverRotation = {1.0, 0.0, 0.0, 0.0};
        pose.qDriverFromHeadRotation = {1.0, 0.0, 0.0, 0.0};

        // Fixed 3-DOF elbow/shoulder anchor slightly right & forward of origin
        pose.vecPosition[0] = 0.25;  // 25 cm right
        pose.vecPosition[1] = 1.10;  // 1.1 m height
        pose.vecPosition[2] = -0.35; // 35 cm forward

        // Map Android (x, y, z, w) -> OpenVR (w, x, z, -y)
        pose.qRotation.w = state_->qw.load();
        pose.qRotation.x = state_->qx.load();
        pose.qRotation.y = state_->qz.load();
        pose.qRotation.z = -state_->qy.load();

        return pose;
    }

    void RunFrame() {
        if (device_id_ == k_unTrackedDeviceIndexInvalid) return;

        VRServerDriverHost()->TrackedDevicePoseUpdated(device_id_, GetPose(), sizeof(DriverPose_t));

        float trig = state_->trigger.load();
        VRDriverInput()->UpdateScalarComponent(trigger_handle_, trig, 0.0);
        VRDriverInput()->UpdateBooleanComponent(trigger_click_handle_, trig > 0.5f, 0.0);
    }

private:
    SharedHandState* state_;
    uint32_t device_id_ = k_unTrackedDeviceIndexInvalid;
    VRInputComponentHandle_t trigger_handle_ = k_ulInvalidInputComponentHandle;
    VRInputComponentHandle_t trigger_click_handle_ = k_ulInvalidInputComponentHandle;
};

class ServerProvider : public IServerTrackedDeviceProvider {
public:
    EVRInitError Init(IVRDriverContext* pDriverContext) override {
        VR_INIT_SERVER_DRIVER_CONTEXT(pDriverContext);

        running_ = true;
        udp_thread_ = std::thread([this]() { UdpLoop(); });

        right_hand_ = new RightHandController(&state_);
        VRServerDriverHost()->TrackedDeviceAdded(
            "android_right_hand_01", TrackedDeviceClass_Controller, right_hand_
        );
        return VRInitError_None;
    }

    void Cleanup() override {
        running_ = false;
        if (sock_ != INVALID_SOCKET) closesocket(sock_);
        if (udp_thread_.joinable()) udp_thread_.join();
        delete right_hand_;
        right_hand_ = nullptr;
        WSACleanup();
    }

    const char* const* GetInterfaceVersions() override { return k_InterfaceVersions; }
    void RunFrame() override {
        if (right_hand_) right_hand_->RunFrame();
    }
    bool ShouldBlockStandbyMode() override { return false; }
    void EnterStandby() override {}
    void LeaveStandby() override {}

private:
    void UdpLoop() {
        WSADATA wsa;
        WSAStartup(MAKEWORD(2, 2), &wsa);
        sock_ = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);

        sockaddr_in addr{};
        addr.sin_family = AF_INET;
        addr.sin_port = htons(5555);
        addr.sin_addr.s_addr = INADDR_ANY;
        bind(sock_, reinterpret_cast<sockaddr*>(&addr), sizeof(addr));

        uint32_t packet[5];
        while (running_) {
            int len = recvfrom(sock_, reinterpret_cast<char*>(packet), sizeof(packet), 0, nullptr, nullptr);
            if (len == 20) {
                state_.qx.store(SwapFloat(packet[0]));
                state_.qy.store(SwapFloat(packet[1]));
                state_.qz.store(SwapFloat(packet[2]));
                state_.qw.store(SwapFloat(packet[3]));
                state_.trigger.store(SwapFloat(packet[4]));
            }
        }
    }

    SharedHandState state_;
    RightHandController* right_hand_ = nullptr;
    std::atomic<bool> running_{false};
    std::thread udp_thread_;
    SOCKET sock_ = INVALID_SOCKET;
};

static ServerProvider g_provider;

extern "C" __declspec(dllexport) void* HmdDriverFactory(const char* pInterfaceName, int* pReturnCode) {
    if (0 == std::strcmp(IServerTrackedDeviceProvider_Version, pInterfaceName)) {
        return &g_provider;
    }
    if (pReturnCode) *pReturnCode = VRInitError_Init_InterfaceNotFound;
    return nullptr;
}