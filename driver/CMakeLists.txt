# CMakeList.txt : CMake project for OpenVRTestDriver, include source and define
# project specific logic here.
#
cmake_minimum_required (VERSION 3.15)

# Enable Hot Reload for MSVC compilers if supported.
if (POLICY CMP0141)
  cmake_policy(SET CMP0141 NEW)
  set(CMAKE_MSVC_DEBUG_INFORMATION_FORMAT "$<IF:$<AND:$<C_COMPILER_ID:MSVC>,$<CXX_COMPILER_ID:MSVC>>,$<$<CONFIG:Debug,RelWithDebInfo>:EditAndContinue>,$<$<CONFIG:Debug,RelWithDebInfo>:ProgramDatabase>>")
endif()

project ("OpenVRTestDriver")

set(DRIVER_INSTALL_DIR "C:/vr_drivers/androidhand/bin/win64" CACHE PATH "SteamVR driver bin/win64 directory")

add_library(driver_androidhand SHARED
  "OpenVRTestDriver.cpp"
  "OpenVRTestDriver.h"
  "UdpPosePacket.h"
  "LeftHandTrackerDriver.cpp"
  "LeftHandTrackerDriver.h"
  "RightHandTrackerDriver.cpp"
  "RightHandTrackerDriver.h"
  "MyHmdDriver.cpp"
  "MyHmdDriver.h"
  "H264Encoder.cpp"
  "H264Encoder.h"
  "TcpVideoServer.cpp"
  "TcpVideoServer.h"
)

target_include_directories(driver_androidhand PRIVATE include)
target_link_libraries(driver_androidhand PRIVATE ws2_32 d3d11 dxgi mfplat mfuuid wmcodecdspuuid ole32)

set_target_properties(driver_androidhand PROPERTIES
  CXX_STANDARD 20
  CXX_STANDARD_REQUIRED ON
  MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>"
)

# Auto-deploy driver DLL to SteamVR driver folder after build
if (DRIVER_INSTALL_DIR)
  add_custom_command(TARGET driver_androidhand POST_BUILD
    COMMAND ${CMAKE_COMMAND} -E make_directory "${DRIVER_INSTALL_DIR}"
    COMMAND ${CMAKE_COMMAND} -E copy_if_different
      "$<TARGET_FILE:driver_androidhand>"
      "${DRIVER_INSTALL_DIR}/$<TARGET_FILE_NAME:driver_androidhand>"
    COMMENT "Deploying $<TARGET_FILE_NAME:driver_androidhand> to ${DRIVER_INSTALL_DIR}"
  )
endif()