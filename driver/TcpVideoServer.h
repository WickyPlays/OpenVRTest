#pragma once

#include <winsock2.h>
#include <cstddef>
#include <cstdint>

class TcpVideoServer {
public:
	bool Start(uint16_t port = 9996);
	void Stop();

	// Non-blocking: accepts a client if one is waiting, then sends [4-byte len][data].
	// Returns true if sent to a connected client.
	bool SendFrame(const uint8_t* data, size_t size);

	bool HasClient() const { return client_sock_ != INVALID_SOCKET; }

	// Non-blocking: accepts a waiting client if none is connected, returns true if a client is active.
	bool PollHasClient();

private:
	void TryAcceptClient();
	bool SendAll(const uint8_t* data, size_t size);
	void CloseClient();

	SOCKET listen_sock_ = INVALID_SOCKET;
	SOCKET client_sock_ = INVALID_SOCKET;
};
