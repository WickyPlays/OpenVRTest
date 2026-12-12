#pragma once

#include <cstdint>

#pragma pack(push, 1)
struct HmdRotPacket {
	float qw;
	float qx;
	float qy;
	float qz;
};

struct HandPosPacket {
	float px;
	float py;
	float pz;
};

struct HandRotInputPacket {
	float qw;
	float qx;
	float qy;
	float qz;
	float trigger;
	uint8_t menu;
	uint8_t grip;
};

struct DevicePosePacket {
	float px;
	float py;
	float pz;
	float qw;
	float qx;
	float qy;
	float qz;
};

struct HandPosePacket {
	float px;
	float py;
	float pz;
	float qw;
	float qx;
	float qy;
	float qz;
	float trigger;
	uint8_t menu;
	uint8_t grip;
};

struct HmdOffsetPacket {
	char magic[4]; // "HOFF"
	float ox;
	float oy;
	float oz;
	float qw;
	float qx;
	float qy;
	float qz;
};

struct HeightOffsetPacket {
	char magic[4]; // "YOFF"
	float dy;
};
#pragma pack(pop)
