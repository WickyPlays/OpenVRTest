#pragma once

#include <mfapi.h>
#include <mftransform.h>
#include <wrl/client.h>
#include <cstdint>
#include <vector>

class H264Encoder {
public:
    bool Init(uint32_t width, uint32_t height, uint32_t fps = 60, uint32_t bitrate = 6'000'000);
    void Shutdown();

    // Converts BGRA (or RGBA if is_bgra == false) -> NV12 and encodes to H.264 Annex-B bytes.
    // Returns true if out_h264 received encoded bytes for this frame.
    bool EncodeFrame(
        const uint8_t* pixels,
        uint32_t row_pitch,
        bool is_bgra,
        std::vector<uint8_t>& out_h264
    );

private:
    static void BgraToNv12(
        const uint8_t* src,
        uint32_t src_pitch,
        uint32_t width,
        uint32_t height,
        bool is_bgra,
        uint8_t* dst_nv12
    );

    Microsoft::WRL::ComPtr<IMFTransform> mft_;
    uint32_t width_ = 0;
    uint32_t height_ = 0;
    uint32_t fps_ = 60;
    uint64_t frame_index_ = 0;
    bool mf_started_ = false;
    bool mft_provides_samples_ = false;
    DWORD out_buffer_size_ = 0;
};