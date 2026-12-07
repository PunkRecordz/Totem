use std::sync::OnceLock;

use rayon::{ThreadPool, ThreadPoolBuilder};

static WORKER_COUNT: OnceLock<usize> = OnceLock::new();
static NATIVE_POOL: OnceLock<ThreadPool> = OnceLock::new();

fn resolve_worker_count() -> usize {
    for key in ["TOTEM_THREADS", "RAYON_NUM_THREADS"] {
        if let Ok(raw) = std::env::var(key)
            && let Ok(parsed) = raw.trim().parse::<usize>()
            && parsed >= 1
        {
            return parsed.clamp(1, 64);
        }
    }

    let logical = std::thread::available_parallelism()
        .map(|count| count.get())
        .unwrap_or(4);
    (logical / 2).clamp(2, 8)
}

pub fn worker_count() -> usize {
    *WORKER_COUNT.get_or_init(resolve_worker_count)
}

pub fn bandwidth_worker_count() -> usize {
    worker_count().min(6)
}

fn pool() -> &'static ThreadPool {
    NATIVE_POOL.get_or_init(|| {
        ThreadPoolBuilder::new()
            .num_threads(worker_count())
            .thread_name(|index| format!("totem-native-{index}"))
            .build()
            .expect("failed to build totem native thread pool")
    })
}

pub fn install<OP, R>(operation: OP) -> R
where
    OP: FnOnce() -> R + Send,
    R: Send,
{
    if worker_count() <= 1 {
        operation()
    } else {
        pool().install(operation)
    }
}
