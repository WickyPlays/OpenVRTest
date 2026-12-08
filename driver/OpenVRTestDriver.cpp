// OpenVRTestDriver.cpp : Defines the entry point for the application.
//

#include "OpenVRTestDriver.h"
#include "LeftHandTrackerDriver.h"
#include "RightHandTrackerDriver.h"
#include "MyHmdDriver.h"

#include <cstring>
#include <openvr_driver.h>

using namespace vr;

class MyServerTrackedDeviceProvider : public vr::IServerTrackedDeviceProvider {
private:
	LeftHandTrackerDriver* left_hand_ = nullptr;
	RightHandTrackerDriver* right_hand_ = nullptr;
	MyHmdDriver* hmd_ = nullptr;

public:
	virtual EVRInitError Init(vr::IVRDriverContext* pDriverContext) override
	{
		VR_INIT_SERVER_DRIVER_CONTEXT(pDriverContext);
		VRDriverLog()->Log("androidhand: Skeleton driver initialized!\n");

		left_hand_ = new LeftHandTrackerDriver();
		VRServerDriverHost()->TrackedDeviceAdded(
			"android_left_hand_01", TrackedDeviceClass_Controller, left_hand_
		);

		right_hand_ = new RightHandTrackerDriver();
		VRServerDriverHost()->TrackedDeviceAdded(
			"android_right_hand_01", TrackedDeviceClass_Controller, right_hand_
		);

		hmd_ = new MyHmdDriver();
		VRServerDriverHost()->TrackedDeviceAdded("android_hmd_01", TrackedDeviceClass_HMD, hmd_);

		return VRInitError_None;
	}

	virtual const char* const* GetInterfaceVersions() override {
		return vr::k_InterfaceVersions;
	}

	virtual void RunFrame() override {
		if (hmd_) hmd_->RunFrame();
		if (left_hand_) left_hand_->RunFrame();
		if (right_hand_) right_hand_->RunFrame();
	}

	virtual void Cleanup() override {
		VRDriverLog()->Log("Cleaning up VR virtual devices...\n");

		delete left_hand_;
		left_hand_ = nullptr;
		delete right_hand_;
		right_hand_ = nullptr;
		delete hmd_;
		hmd_ = nullptr;
		VR_CLEANUP_SERVER_DRIVER_CONTEXT();
	}

	virtual bool ShouldBlockStandbyMode() override {
		return true;
	}
	virtual void EnterStandby() override {}
	virtual void LeaveStandby() override {}
};

class MyWatchdogProvider : public vr::IVRWatchdogProvider {
	virtual EVRInitError Init(IVRDriverContext* pDriverContext) override {
		return VRInitError_None;
	}

	virtual void Cleanup() override {}
};

static MyServerTrackedDeviceProvider device_provider;
MyWatchdogProvider watchdog_provider;

extern "C" __declspec(dllexport)
void* HmdDriverFactory(const char* pInterfaceName, int* pReturnCode)
{
	if (0 == strcmp(IServerTrackedDeviceProvider_Version, pInterfaceName))
	{
		return &device_provider; //return a pointer to your vr::IServerTrackedDeviceProvider object
	}
	if (0 == strcmp(IVRWatchdogProvider_Version, pInterfaceName))
	{
		return &watchdog_provider; //return a pointer to your vr::IVRWatchdogProvider object
	}

	if (pReturnCode)
		*pReturnCode = VRInitError_Init_InterfaceNotFound;

	return NULL;
}
