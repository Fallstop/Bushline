//! Every shader entry point, translated to GLSL ES 3.00 the way wgpu's
//! WebGL2 backend does at run time, must be something strict ES compilers
//! accept. Desktop drivers and ANGLE forgive a lot; Mali, for one, rejected
//! the local `float[6]` naga writes for a WGSL array ("S0032: no default
//! precision defined for variable 'float[6]'").
//!
//! With `glslangValidator` on the PATH (or named by `TOPO_GLSLANG`) the
//! output is also compiled by the Khronos reference front end; set
//! `TOPO_REQUIRE_GLSLANG=1` to fail when it is missing. glslang accepts that
//! `float[6]`, so the scan for local arrays is what catches it.

use naga::back::glsl;
use naga::valid::{Capabilities, ValidationFlags, Validator};

const SHADERS: [(&str, &str); 2] = [("shader.wgsl", include_str!("../src/shader.wgsl")), ("compose.wgsl", include_str!("../src/compose.wgsl"))];

/// GLSL ES 3.00 for each entry point of `src`: (entry, stage, source).
fn translate(file: &str, src: &str) -> Vec<(String, naga::ShaderStage, String)> {
    let module = naga::front::wgsl::parse_str(src).unwrap_or_else(|e| panic!("{file}: {}", e.emit_to_string(src)));
    let info =
        Validator::new(ValidationFlags::all(), Capabilities::default()).validate(&module).unwrap_or_else(|e| panic!("{file}: {}", e.emit_to_string(src)));
    // As wgpu-hal's GLES device: WebGL2 is ES 3.00, and these are the flags it sets there.
    let options = glsl::Options {
        version: glsl::Version::Embedded { version: 300, is_webgl: true },
        writer_flags: glsl::WriterFlags::ADJUST_COORDINATE_SPACE | glsl::WriterFlags::FORCE_POINT_SIZE,
        binding_map: Default::default(),
        zero_initialize_workgroup_memory: true,
    };
    let unchecked = naga::proc::BoundsCheckPolicy::Unchecked;
    let policies = naga::proc::BoundsCheckPolicies { index: unchecked, buffer: unchecked, image_load: unchecked, binding_array: unchecked };
    module
        .entry_points
        .iter()
        .map(|ep| {
            let pipeline = glsl::PipelineOptions { shader_stage: ep.stage, entry_point: ep.name.clone(), multiview: None };
            let mut out = String::new();
            glsl::Writer::new(&mut out, &module, &info, &options, &pipeline, policies)
                .and_then(|mut w| w.write().map(|_| ()))
                .unwrap_or_else(|e| panic!("{file} {}: {e}", ep.name));
            (ep.name.clone(), ep.stage, out)
        })
        .collect()
}

/// Constructs some ES compilers reject although the specification allows
/// them: arrays declared or constructed inside a function. Struct members
/// (the uniform block's tables) are fine.
fn strict_es_problems(glsl: &str) -> Vec<String> {
    let mut problems = Vec::new();
    let mut depth = 0usize;
    // Whether each open brace began a function body.
    let mut bodies: Vec<bool> = Vec::new();
    for (n, line) in glsl.lines().enumerate() {
        let in_body = bodies.iter().any(|b| *b);
        if in_body {
            let code = line.split("//").next().unwrap_or("");
            // `T name[N]` or `T[N] name` declares an array; `T[N](` constructs one.
            let declares = code.split(['=', ';']).next().is_some_and(|decl| {
                let decl = decl.trim();
                let words: Vec<&str> = decl.split_whitespace().collect();
                words.len() >= 2 && !decl.contains('(') && words.iter().any(|w| w.contains('['))
            });
            let constructs = code.contains("](");
            if declares || constructs {
                problems.push(format!("line {}: local array: {}", n + 1, line.trim()));
            }
        }
        for c in line.chars() {
            match c {
                '{' => {
                    depth += 1;
                    let head = line.split('{').next().unwrap_or("");
                    bodies.push(head.contains(')') && !in_body);
                }
                '}' => {
                    depth = depth.saturating_sub(1);
                    bodies.pop();
                }
                _ => {}
            }
        }
    }
    problems
}

fn glslang() -> Option<std::path::PathBuf> {
    if let Some(p) = std::env::var_os("TOPO_GLSLANG") {
        return Some(p.into());
    }
    std::env::var_os("PATH").and_then(|paths| std::env::split_paths(&paths).map(|d| d.join("glslangValidator")).find(|p| p.is_file()))
}

#[test]
fn every_entry_point_translates_to_strict_glsl_es_300() {
    let validator = glslang();
    if validator.is_none() {
        assert!(std::env::var_os("TOPO_REQUIRE_GLSLANG").is_none(), "TOPO_REQUIRE_GLSLANG is set but glslangValidator was not found");
        eprintln!("glslangValidator not found: checking naga's output without compiling it");
    }
    let dir = std::env::temp_dir().join(format!("topo-glsl-{}", std::process::id()));
    std::fs::create_dir_all(&dir).unwrap();
    let mut failures = Vec::new();
    let mut entries = 0;
    for (file, src) in SHADERS {
        for (entry, stage, glsl) in translate(file, src) {
            entries += 1;
            for p in strict_es_problems(&glsl) {
                failures.push(format!("{file} {entry}: {p}"));
            }
            if stage == naga::ShaderStage::Fragment && !glsl.contains("precision highp float;") {
                failures.push(format!("{file} {entry}: no default float precision"));
            }
            let Some(validator) = &validator else { continue };
            let ext = if stage == naga::ShaderStage::Vertex { "vert" } else { "frag" };
            let path = dir.join(format!("{}-{entry}.{ext}", file.trim_end_matches(".wgsl")));
            std::fs::write(&path, &glsl).unwrap();
            let out = std::process::Command::new(validator).arg(&path).output().expect("running glslangValidator");
            if !out.status.success() {
                failures.push(format!(
                    "{file} {entry}: glslang rejected it:\n{}{}",
                    String::from_utf8_lossy(&out.stdout),
                    String::from_utf8_lossy(&out.stderr)
                ));
            }
        }
    }
    let _ = std::fs::remove_dir_all(&dir);
    assert!(entries >= 13, "expected every entry point, found {entries}");
    assert!(failures.is_empty(), "{}", failures.join("\n"));
}

#[test]
fn the_strict_check_catches_a_local_array() {
    let bad = "#version 300 es\nprecision highp float;\nvoid main() {\n    float local[6] = float[6](0.0, 0.0, 0.0, 0.0, 0.0, 0.0);\n}\n";
    assert_eq!(strict_es_problems(bad).len(), 1);
    let fine = "struct View {\n    vec4 patterns[32];\n};\nvoid main() {\n    vec4 a = view.patterns[3];\n}\n";
    assert!(strict_es_problems(fine).is_empty(), "{:?}", strict_es_problems(fine));
}
