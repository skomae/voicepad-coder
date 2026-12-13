package com.voicepad.app.llm

import com.voicepad.models.ModelSource

/**
 * Small on-device instruction-following models for the text transformer.
 * All run as Q4_K_M GGUF via llama.cpp. [downloadSizeMb] is the real size of
 * the Q4_K_M file; [inferenceRamGb] is an approximate peak-RAM budget (weights
 * + KV cache + activations) used only for device guidance.
 */
enum class LlmChoice(
    val displayName: String,
    val shortName: String,
    val fileName: String,
    /** With the commit in it, so it always serves the file [sha256] belongs to. */
    private val downloadUrl: String,
    val downloadSizeMb: Int,
    val inferenceRamGb: Double,
    private val bytes: Long,
    val sha256: String,
) {
    QWEN_0_5B(
        "Qwen2.5 0.5B Instruct",
        "Qwen 0.5B",
        "qwen2.5-0.5b-instruct-q4_k_m.gguf",
        "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/9217f5db79a29953eb74d5343926648285ec7e67/qwen2.5-0.5b-instruct-q4_k_m.gguf",
        469,
        0.6,
        491_400_032L, "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db",
    ),
    GEMMA_3_1B(
        "Gemma 3 1B it",
        "Gemma 1B",
        "gemma-3-1b-it-Q4_K_M.gguf",
        "https://huggingface.co/ggml-org/gemma-3-1b-it-GGUF/resolve/f9c28bcd85737ffc5aef028638d3341d49869c27/gemma-3-1b-it-Q4_K_M.gguf",
        769,
        0.9,
        806_058_240L, "8ccc5cd1f1b3602548715ae25a66ed73fd5dc68a210412eea643eb20eb75a135",
    ),
    QWEN_1_5B(
        "Qwen2.5 1.5B Instruct",
        "Qwen 1.5B",
        "qwen2.5-1.5b-instruct-q4_k_m.gguf",
        "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/91cad51170dc346986eccefdc2dd33a9da36ead9/qwen2.5-1.5b-instruct-q4_k_m.gguf",
        1066,
        1.2,
        1_117_320_736L, "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e",
    );

    val source: ModelSource get() = ModelSource(downloadUrl, bytes, sha256)

    val approximateSize: String get() = "~$downloadSizeMb MB download"
}
