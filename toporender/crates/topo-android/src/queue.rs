//! A queue whose workers can tell that there has been nothing to do for a while.

use crate::layer::lock;
use std::collections::VecDeque;
use std::sync::{Condvar, Mutex};
use std::time::Duration;

pub(crate) struct Queue<T> {
    /// Nothing once it is closed.
    jobs: Mutex<Option<VecDeque<T>>>,
    news: Condvar,
}

#[derive(Debug, PartialEq)]
pub(crate) enum Next<T> {
    Job(T),
    /// Nothing came for as long as the worker cared to wait.
    Idle,
    Closed,
}

impl<T> Queue<T> {
    pub fn new() -> Queue<T> {
        Queue { jobs: Mutex::new(Some(VecDeque::new())), news: Condvar::new() }
    }

    pub fn push(&self, job: T) {
        if let Some(jobs) = &mut *lock(&self.jobs) {
            jobs.push_back(job);
        }
        self.news.notify_one();
    }

    /// Drop what is left and send the workers home.
    pub fn close(&self) {
        let left = lock(&self.jobs).take();
        self.news.notify_all();
        drop(left);
    }

    /// The oldest job, waiting for one no longer than `patience`, or for ever.
    pub fn next(&self, patience: Option<Duration>) -> Next<T> {
        let empty = |jobs: &mut Option<VecDeque<T>>| jobs.as_ref().is_some_and(VecDeque::is_empty);
        let jobs = lock(&self.jobs);
        let mut jobs = match patience {
            Some(patience) => self.news.wait_timeout_while(jobs, patience, empty).unwrap_or_else(|e| e.into_inner()).0,
            None => self.news.wait_while(jobs, empty).unwrap_or_else(|e| e.into_inner()),
        };
        match &mut *jobs {
            Some(jobs) => jobs.pop_front().map_or(Next::Idle, Next::Job),
            None => Next::Closed,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn jobs_come_in_order_and_an_idle_worker_hears_of_it() {
        let queue = Queue::new();
        queue.push(1);
        queue.push(2);
        let soon = Some(Duration::from_millis(1));
        assert_eq!([queue.next(None), queue.next(soon), queue.next(soon)], [Next::Job(1), Next::Job(2), Next::Idle]);
    }

    #[test]
    fn every_waiting_worker_goes_home_when_the_queue_closes() {
        let queue = Queue::new();
        std::thread::scope(|s| {
            let workers = [None, None, Some(Duration::from_secs(60))].map(|patience| {
                s.spawn({
                    let queue = &queue;
                    move || queue.next(patience)
                })
            });
            std::thread::sleep(Duration::from_millis(20));
            queue.close();
            queue.push(1);
            assert!(workers.into_iter().all(|w| w.join().unwrap() == Next::Closed));
        });
        assert_eq!(queue.next(None), Next::Closed);
    }
}
