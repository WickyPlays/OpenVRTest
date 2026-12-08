#include "H264Encoder.h"

#include <codecapi.h>
#include <mferror.h>
#include <wmcodecdsp.h>
#include <algorithm>
#include <cstring>

bool H264Encoder::Init(uint32_t width, uint32_t height, uint32_t fps, uint32_t bitrate) {
    Shutdown();
    width_ = width;
    height_ = height;
    fps_ = fps;
    frame_index_ = 0;

    HRESULT hr = MFStartup(MF_VERSION);
    if (FAILED(hr)) return false;
    mf_started_ = true;

    // 1. Instantiate Microsoft's built-in H.264 encoder MFT
    hr = CoCreateInstance(
        CLSID_CMSH264EncoderMFT,
        nullptr,
        CLSCTX_INPROC_SERVER,
        IID_PPV_ARGS(mft_.GetAddressOf())
    );
    if (FAILED(hr)) { Shutdown(); return false; }

    // 2. Configure low-latency & keyframe interval (1 keyframe per second)
    Microsoft::WRL::ComPtr<ICodecAPI> codec_api;
    if (SUCCEEDED(mft_.As(&codec_api))) {
        VARIANT v{};
        v.vt = VT_BOOL;
        v.boolVal = VARIANT_TRUE;
        codec_api->SetValue(&CODECAPI_AVLowLatencyMode, &v);

        v.vt = VT_UI4;
        v.ulVal = fps;
        codec_api->SetValue(&CODECAPI_AVEncMPVGOPSize, &v);
    }

    // 3. Set OUTPUT type first (H.264 Baseline profile = no B-frames = lowest latency)
    Microsoft::WRL::ComPtr<IMFMediaType> out_type;
    if (FAILED(MFCreateMediaType(out_type.GetAddressOf()))) { Shutdown(); return false; }
    out_type->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video);
    out_type->SetGUID(MF_MT_SUBTYPE, MFVideoFormat_H264);
    out_type->SetUINT32(MF_MT_AVG_BITRATE, bitrate);
    out_type->SetUINT32(MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive);
    out_type->SetUINT32(MF_MT_MPEG2_PROFILE, eAVEncH264VProfile_Base);
    MFSetAttributeSize(out_type.Get(), MF_MT_FRAME_SIZE, width, height);
    MFSetAttributeRatio(out_type.Get(), MF_MT_FRAME_RATE, fps, 1);

    if (FAILED(mft_->SetOutputType(0, out_type.Get(), 0))) { Shutdown(); return false; }

    // 4. Set INPUT type second (NV12)
    Microsoft::WRL::ComPtr<IMFMediaType> in_type;
    if (FAILED(MFCreateMediaType(in_type.GetAddressOf()))) { Shutdown(); return false; }
    in_type->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video);
    in_type->SetGUID(MF_MT_SUBTYPE, MFVideoFormat_NV12);
    in_type->SetUINT32(MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive);
    MFSetAttributeSize(in_type.Get(), MF_MT_FRAME_SIZE, width, height);
    MFSetAttributeRatio(in_type.Get(), MF_MT_FRAME_RATE, fps, 1);

    if (FAILED(mft_->SetInputType(0, in_type.Get(), 0))) { Shutdown(); return false; }

    // 5. Query output buffer requirements and start streaming
    MFT_OUTPUT_STREAM_INFO stream_info{};
    if (FAILED(mft_->GetOutputStreamInfo(0, &stream_info))) { Shutdown(); return false; }
    mft_provides_samples_ = (stream_info.dwFlags & MFT_OUTPUT_STREAM_PROVIDES_SAMPLES) != 0;
    out_buffer_size_ = (stream_info.cbSize > 0) ? stream_info.cbSize : (width * height);

    mft_->ProcessMessage(MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, 0);
    mft_->ProcessMessage(MFT_MESSAGE_NOTIFY_START_OF_STREAM, 0);
    return true;
}

void H264Encoder::Shutdown() {
    if (mft_) {
        mft_->ProcessMessage(MFT_MESSAGE_NOTIFY_END_OF_STREAM, 0);
        mft_.Reset();
    }
    if (mf_started_) {
        MFShutdown();
        mf_started_ = false;
    }
}

void H264Encoder::BgraToNv12(
    const uint8_t* src, uint32_t src_pitch,
    uint32_t width, uint32_t height, bool is_bgra, uint8_t* dst_nv12)
{
    uint8_t* y_plane = dst_nv12;
    uint8_t* uv_plane = dst_nv12 + (width * height);

    auto clamp8 = [](int v) -> uint8_t {
        return static_cast<uint8_t>(std::clamp(v, 0, 255));
        };

    for (uint32_t y = 0; y < height; ++y) {
        const uint8_t* row = src + y * src_pitch;
        uint8_t* y_row = y_plane + y * width;
        uint8_t* uv_row = uv_plane + (y / 2) * width;

        for (uint32_t x = 0; x < width; ++x) {
            const uint8_t* px = row + x * 4;
            int r = is_bgra ? px[2] : px[0];
            int g = px[1];
            int b = is_bgra ? px[0] : px[2];

            // BT.601 RGB -> Y
            y_row[x] = clamp8(((66 * r + 129 * g + 25 * b + 128) >> 8) + 16);

            // Subsample U, V on even rows & columns
            if ((y % 2 == 0) && (x % 2 == 0)) {
                uv_row[x] = clamp8(((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128);
                uv_row[x + 1] = clamp8(((112 * r - 94 * g - 18 * b + 128) >> 8) + 128);
            }
        }
    }
}

bool H264Encoder::EncodeFrame(
    const uint8_t* pixels, uint32_t row_pitch, bool is_bgra, std::vector<uint8_t>& out_h264)
{
    out_h264.clear();
    if (!mft_ || !pixels) return false;

    // 1. Create input NV12 sample
    const DWORD nv12_size = width_ * height_ * 3 / 2;
    Microsoft::WRL::ComPtr<IMFMediaBuffer> in_buf;
    if (FAILED(MFCreateMemoryBuffer(nv12_size, in_buf.GetAddressOf()))) return false;

    BYTE* dst = nullptr;
    if (FAILED(in_buf->Lock(&dst, nullptr, nullptr))) return false;
    BgraToNv12(pixels, row_pitch, width_, height_, is_bgra, dst);
    in_buf->Unlock();
    in_buf->SetCurrentLength(nv12_size);

    Microsoft::WRL::ComPtr<IMFSample> in_sample;
    if (FAILED(MFCreateSample(in_sample.GetAddressOf()))) return false;
    in_sample->AddBuffer(in_buf.Get());

    const LONGLONG frame_dur = 10'000'000LL / fps_; // 100-ns units
    in_sample->SetSampleTime(static_cast<LONGLONG>(frame_index_) * frame_dur);
    in_sample->SetSampleDuration(frame_dur);
    ++frame_index_;

    // 2. Feed frame to encoder
    if (FAILED(mft_->ProcessInput(0, in_sample.Get(), 0))) return false;

    // 3. Drain encoded H.264 output
    while (true) {
        MFT_OUTPUT_DATA_BUFFER out_data{};
        Microsoft::WRL::ComPtr<IMFSample> out_sample;

        if (!mft_provides_samples_) {
            Microsoft::WRL::ComPtr<IMFMediaBuffer> out_buf;
            if (FAILED(MFCreateSample(out_sample.GetAddressOf()))) break;
            if (FAILED(MFCreateMemoryBuffer(out_buffer_size_, out_buf.GetAddressOf()))) break;
            out_sample->AddBuffer(out_buf.Get());
            out_data.pSample = out_sample.Get();
        }

        DWORD status = 0;
        HRESULT hr = mft_->ProcessOutput(0, 1, &out_data, &status);
        if (hr == MF_E_TRANSFORM_NEED_MORE_INPUT) break;
        if (FAILED(hr)) break;

        Microsoft::WRL::ComPtr<IMFMediaBuffer> encoded_buf;
        if (out_data.pSample &&
            SUCCEEDED(out_data.pSample->ConvertToContiguousBuffer(encoded_buf.GetAddressOf()))) {
            BYTE* enc_ptr = nullptr;
            DWORD enc_len = 0;
            if (SUCCEEDED(encoded_buf->Lock(&enc_ptr, nullptr, &enc_len))) {
                out_h264.insert(out_h264.end(), enc_ptr, enc_ptr + enc_len);
                encoded_buf->Unlock();
            }
        }

        if (mft_provides_samples_ && out_data.pSample) {
            out_data.pSample->Release();
        }
    }

    return !out_h264.empty();
}