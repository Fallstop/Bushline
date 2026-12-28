# Notices

What these packages take from others. The type in the packs has its own licence: see "Type licence" in
[the renderer's README](../README.md).

## Code

**Skia**, https://skia.org/, by way of **tiny-skia**, https://github.com/linebender/tiny-skia. How finely a curve is cut
in `proof/curves.blood` follows its edge builder, Copyright 2006 The Android Open Source Project. BSD-3-Clause:

> Copyright (c) 2011 Google Inc. All rights reserved.
> Copyright (c) 2020 Yevhenii Reizner All rights reserved.
>
> Redistribution and use in source and binary forms, with or without
> modification, are permitted provided that the following conditions are
> met:
>
>   * Redistributions of source code must retain the above copyright
>     notice, this list of conditions and the following disclaimer.
>
>   * Redistributions in binary form must reproduce the above copyright
>     notice, this list of conditions and the following disclaimer in
>     the documentation and/or other materials provided with the
>     distribution.
>
>   * Neither the name of the copyright holder nor the names of its
>     contributors may be used to endorse or promote products derived
>     from this software without specific prior written permission.
>
> THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
> "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT
> LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR
> A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT
> OWNER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,
> SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT
> LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE,
> DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY
> THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
> (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
> OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.

**kurbo**, https://github.com/linebender/kurbo. The order of the sums of a circle's quarter in `carto/svg/paths.blood` is
that of its arcs, Copyright 2019 the Kurbo Authors. Apache-2.0 or MIT, here MIT:

> Copyright (c) 2018 Raph Levien
>
> Permission is hereby granted, free of charge, to any
> person obtaining a copy of this software and associated
> documentation files (the "Software"), to deal in the
> Software without restriction, including without
> limitation the rights to use, copy, modify, merge,
> publish, distribute, sublicense, and/or sell copies of
> the Software, and to permit persons to whom the Software
> is furnished to do so, subject to the following
> conditions:
>
> The above copyright notice and this permission notice
> shall be included in all copies or substantial portions
> of the Software.
>
> THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF
> ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED
> TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A
> PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT
> SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY
> CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION
> OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR
> IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER
> DEALINGS IN THE SOFTWARE.

**FreeBSD's msun**, https://www.freebsd.org/. The notice stands in `net/msun.blood`, for that file and `net/msun_exp.blood`.

## Libraries

The programs `topo` and `topo-watch` have parts of [Blood](https://github.com/anomalyco/blood)'s standard library and
runtime compiled into them (MIT, Copyright (c) 2026 Anomaly). They use these libraries of the machine they run on, and
nothing of them is copied here:

- the C library, for the sines and logarithms of the projection
- [zstd](https://github.com/facebook/zstd) (BSD-3-Clause or GPL-2.0), in `topo` alone
- the [Vulkan loader](https://github.com/KhronosGroup/Vulkan-Loader) (Apache-2.0), in `topo` alone
