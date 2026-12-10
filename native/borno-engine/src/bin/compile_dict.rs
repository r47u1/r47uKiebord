use borno_engine::dictionary::compile_combined_file;
use std::fs;
use std::path::Path;

fn main() {
    let args: Vec<String> = std::env::args().collect();

    // 1. If explicit input and output are provided
    if args.len() >= 3 {
        let in_path = Path::new(&args[1]);
        let out_path = Path::new(&args[2]);

        if in_path.is_file() {
            // Single file compilation: compile_dict <input.combined> <output.dict>
            compile_combined_file(in_path, out_path).expect("Failed to compile combined file");
            println!("Successfully compiled {:?} -> {:?}", in_path, out_path);
            return;
        } else if in_path.is_dir() {
            // Directory compilation: compile_dict <src_dir> <out_dir>
            fs::create_dir_all(out_path).expect("Failed to create output directory");
            let mut count = 0;
            for entry in fs::read_dir(in_path).expect("Failed to read source directory").flatten() {
                let path = entry.path();
                if path.extension().and_then(|e| e.to_str()) == Some("combined") {
                    let stem = path.file_stem().unwrap();
                    let target = out_path.join(format!("{}.dict", stem.to_string_lossy()));
                    compile_combined_file(&path, &target).expect("Failed to compile combined file");
                    println!("Compiled {:?} -> {:?}", path.file_name().unwrap(), target);
                    count += 1;
                }
            }
            println!("Successfully compiled {} dictionary files to {:?}", count, out_path);
            return;
        }
    }

    // 2. Default workspace compilation: assets-src/dictionaries -> feature/ime/src/main/assets/dictionaries
    let src_dir = Path::new("../../assets-src/dictionaries");
    let out_dir = Path::new("../../feature/ime/src/main/assets/dictionaries");
    fs::create_dir_all(out_dir).expect("Failed to create out dir");

    // bn.combined is ~12 MB and is stored split in bn.combined.d/part-*
    // (the push tooling used to land it cannot carry a file that large).
    // Reassemble it so the scan below picks it up like any other source.
    let parts_dir = src_dir.join("bn.combined.d");
    if parts_dir.is_dir() {
        let mut parts: Vec<_> = fs::read_dir(&parts_dir)
            .expect("Failed to read bn.combined.d")
            .flatten()
            .map(|e| e.path())
            .filter(|p| {
                p.file_name()
                    .and_then(|n| n.to_str())
                    .map(|n| n.starts_with("part-"))
                    .unwrap_or(false)
            })
            .collect();
        parts.sort();
        if !parts.is_empty() {
            let mut assembled = Vec::new();
            for part in &parts {
                assembled.extend(fs::read(part).expect("Failed to read bn.combined part"));
            }
            let target = src_dir.join("bn.combined");
            fs::write(&target, assembled).expect("Failed to write assembled bn.combined");
            println!(
                "Assembled {:?} from {} parts in {:?}",
                target,
                parts.len(),
                parts_dir
            );
        }
    }

    let mut count = 0;
    if let Ok(entries) = fs::read_dir(src_dir) {
        for entry in entries.flatten() {
            let path = entry.path();
            if path.extension().and_then(|e| e.to_str()) == Some("combined") {
                let stem = path.file_stem().unwrap();
                let target = out_dir.join(format!("{}.dict", stem.to_string_lossy()));
                compile_combined_file(&path, &target).expect("Failed to compile combined file");
                println!("Compiled {:?} -> {:?}", path.file_name().unwrap(), target);
                count += 1;
            }
        }
    }

    if count == 0 {
        eprintln!("Usage:");
        eprintln!("  cargo run --bin compile_dict <input.combined> <output.dict>");
        eprintln!("  cargo run --bin compile_dict <src_dir> <out_dir>");
        eprintln!("  cargo run --bin compile_dict (compiles assets-src/dictionaries/*.combined)");
    } else {
        println!("Successfully compiled {} dictionary files.", count);
    }
}
