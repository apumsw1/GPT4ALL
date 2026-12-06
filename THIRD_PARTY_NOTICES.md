# Third-Party Notices

This Android application reuses native inference engine components from the upstream GPT4All project and its pinned `llama.cpp` dependency.

## 1. GPT4All (`gpt4all-backend`)

- **Upstream Repository**: https://github.com/nomic-ai/gpt4all
- **Upstream Commit Audited**: `b666d16db5aeab8b91aaf7963adcee9c643734d7`
- **Reused Files**:
  - `gpt4all-backend/include/gpt4all-backend/llmodel.h` -> `app/src/main/cpp/include/gpt4all-backend/llmodel.h`
  - `gpt4all-backend/include/gpt4all-backend/llmodel_c.h` -> `app/src/main/cpp/include/gpt4all-backend/llmodel_c.h`
  - `gpt4all-backend/include/gpt4all-backend/sysinfo.h` -> `app/src/main/cpp/include/gpt4all-backend/sysinfo.h`
  - `gpt4all-backend/src/dlhandle.h` -> `app/src/main/cpp/src/dlhandle.h`
  - `gpt4all-backend/src/dlhandle.cpp` -> `app/src/main/cpp/src/dlhandle.cpp`
  - `gpt4all-backend/src/utils.h` -> `app/src/main/cpp/src/utils.h`
  - `gpt4all-backend/src/llmodel_shared.cpp` -> `app/src/main/cpp/src/llmodel_shared.cpp`
  - `gpt4all-backend/src/llmodel.cpp` -> `app/src/main/cpp/src/llmodel.cpp`
  - `gpt4all-backend/src/llmodel_c.cpp` -> `app/src/main/cpp/src/llmodel_c.cpp`
  - `gpt4all-backend/src/llamamodel_impl.h` -> `app/src/main/cpp/src/llamamodel_impl.h`
  - `gpt4all-backend/src/llamamodel.cpp` -> `app/src/main/cpp/src/llamamodel.cpp`
  - `LICENSE.txt` -> `app/src/main/cpp/LICENSE.txt`
- **License**: MIT License (Copyright (c) 2023 Nomic, Inc.)

## 2. llama.cpp / ggml (`gpt4all-backend/deps/llama.cpp-mainline`)

- **Upstream Submodule Repository**: https://github.com/nomic-ai/llama.cpp
- **Pinned Upstream Submodule Commit**: `11f734c3b0334dbae4823b4a7467764e447fc6d6`
- **Reused Files**:
  - `include/llama.h` -> `app/src/main/cpp/third_party/llama.cpp-mainline/include/llama.h`
  - `src/*.h`, `src/*.cpp` (`llama.cpp`, `llama-grammar.cpp`, `llama-sampling.cpp`, `llama-vocab.cpp`, `unicode.cpp`, `unicode-data.cpp`) -> `app/src/main/cpp/third_party/llama.cpp-mainline/src/`
  - `ggml/include/ggml.h`, `ggml-alloc.h`, `ggml-backend.h` -> `app/src/main/cpp/third_party/llama.cpp-mainline/ggml/include/`
  - `ggml/src/ggml.c`, `ggml-alloc.c`, `ggml-backend.c`, `ggml-quants.c`, `ggml-aarch64.c`, and headers -> `app/src/main/cpp/third_party/llama.cpp-mainline/ggml/src/`
  - `LICENSE` -> `app/src/main/cpp/third_party/llama.cpp-mainline/LICENSE`
- **License**: MIT License (Copyright (c) 2023-2024 The ggml authors)

## 3. llamafile CPU Matrix Multiplication Kernels (`sgemm`)

- **Origin**: Bundled within `llama.cpp-mainline` at `ggml/src/llamafile/sgemm.h` and `ggml/src/llamafile/sgemm.cpp` -> `app/src/main/cpp/third_party/llama.cpp-mainline/ggml/src/llamafile/`
- **License**: MIT License (Copyright 2024 Mozilla Foundation)
