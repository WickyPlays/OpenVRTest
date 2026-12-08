#include "TcpVideoServer.h"

#include <ws2tcpip.h>

bool TcpVideoServer::Start(uint16_t port) {
	Stop();

	listen_sock_ = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
	if (listen_sock_ == INVALID_SOCKET) return false;

	BOOL reuse = TRUE;
	setsockopt(listen_sock_, SOL_SOCKET, SO_REUSEADDR, reinterpret_cast<const char*>(&reuse), sizeof(reuse));

	sockaddr_in addr{};
	addr.sin_family = AF_INET;
	addr.sin_port = htons(port);
	addr.sin_addr.s_addr = INADDR_ANY;

	if (bind(listen_sock_, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) != 0 ||
		listen(listen_sock_, 1) != 0) {
		Stop();
		return false;
	}

	u_long non_blocking = 1;
	ioctlsocket(listen_sock_, FIONBIO, &non_blocking);
	return true;
}

void TcpVideoServer::Stop() {
	CloseClient();
	if (listen_sock_ != INVALID_SOCKET) {
		closesocket(listen_sock_);
		listen_sock_ = INVALID_SOCKET;
	}
}

void TcpVideoServer::CloseClient() {
	if (client_sock_ != INVALID_SOCKET) {
		closesocket(client_sock_);
		client_sock_ = INVALID_SOCKET;
	}
}

void TcpVideoServer::TryAcceptClient() {
	if (listen_sock_ == INVALID_SOCKET || client_sock_ != INVALID_SOCKET) return;

	SOCKET incoming = accept(listen_sock_, nullptr, nullptr);
	if (incoming == INVALID_SOCKET) return; // WSAEWOULDBLOCK when no client is waiting

	// IMPORTANT: On Windows, accept() inherits FIONBIO=1 (non-blocking) from listen_sock_.
	// Switch the accepted client back to blocking mode so send() waits for TCP buffer space
	// instead of immediately failing with WSAEWOULDBLOCK and dropping the connection.
	u_long blocking = 0;
	ioctlsocket(incoming, FIONBIO, &blocking);

	// Disable Nagle's algorithm for low-latency video streaming
	BOOL nodelay = TRUE;
	setsockopt(incoming, IPPROTO_TCP, TCP_NODELAY, reinterpret_cast<const char*>(&nodelay), sizeof(nodelay));

	// Larger send buffer so H.264 keyframes don't stall on Wi-Fi bursts
	int snd_buf = 512 * 1024;
	setsockopt(incoming, SOL_SOCKET, SO_SNDBUF, reinterpret_cast<const char*>(&snd_buf), sizeof(snd_buf));

	// Allow up to 1s for Wi-Fi hiccups before considering the client dead
	DWORD send_timeout_ms = 1000;
	setsockopt(incoming, SOL_SOCKET, SO_SNDTIMEO, reinterpret_cast<const char*>(&send_timeout_ms), sizeof(send_timeout_ms));

	client_sock_ = incoming;
}

bool TcpVideoServer::SendAll(const uint8_t* data, size_t size) {
	size_t total_sent = 0;
	while (total_sent < size) {
		int sent = send(
			client_sock_,
			reinterpret_cast<const char*>(data + total_sent),
			static_cast<int>(size - total_sent),
			0
		);
		if (sent <= 0) {
			CloseClient(); // Client disconnected or timed out
			return false;
		}
		total_sent += static_cast<size_t>(sent);
	}
	return true;
}

bool TcpVideoServer::PollHasClient() {
	TryAcceptClient();
	return client_sock_ != INVALID_SOCKET;
}

bool TcpVideoServer::SendFrame(const uint8_t* data, size_t size) {
	if (!data || size == 0) return false;

	TryAcceptClient();
	if (client_sock_ == INVALID_SOCKET) return false;

	uint32_t net_len = htonl(static_cast<uint32_t>(size));
	if (!SendAll(reinterpret_cast<const uint8_t*>(&net_len), sizeof(net_len))) {
		return false;
	}
	return SendAll(data, size);
}
