use super::{targets, validate_order, JavaRandom, QueueError, REPEAT_ONE, SHUFFLE};
use std::collections::HashSet;

/// Queue fields after the host has matched the checkpoint's revision.
/// Progress, track metadata and the persistence format stay with the host.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Snapshot {
    pub index: i32,
    pub mode: i32,
    pub order: Vec<i32>,
    pub pending: Vec<i32>,
    pub history: Vec<i32>,
}

#[derive(Debug, PartialEq, Eq)]
pub enum Insertion {
    Moved(i32),
    Created(i32),
}

pub struct Queue {
    state: Snapshot,
    random: JavaRandom,
}

impl Queue {
    /// Restore legacy source indices. Missing or invalid saved orders are rebuilt
    /// just as on Android. The seed is for new rounds, not boundary previews.
    pub fn restore(size: usize, mut state: Snapshot, seed: i64) -> Result<Self, QueueError> {
        if size > i32::MAX as usize {
            return Err(QueueError::Capacity);
        }
        state.index = state.index.clamp(0, size.saturating_sub(1) as i32);
        state.mode = state.mode.clamp(0, REPEAT_ONE);
        state.history.retain(|&id| (id as usize) < size);
        let mut seen = HashSet::new();
        state
            .pending
            .retain(|&id| (id as usize) < size && id != state.index && seen.insert(id));
        let mut queue = Queue {
            state,
            random: JavaRandom::new(seed),
        };
        match validate_order(size, &queue.state.order) {
            Ok(()) => {}
            Err(QueueError::InvalidOrder) => {
                let mut order = Vec::new();
                order
                    .try_reserve_exact(size)
                    .map_err(|_| QueueError::Capacity)?;
                order.extend(0..size as i32);
                queue.state.order = order;
                queue.reset_order(queue.state.index);
            }
            Err(error) => return Err(error),
        }
        Ok(queue)
    }

    pub fn snapshot(&self) -> &Snapshot {
        &self.state
    }

    fn cursor(&self) -> Option<usize> {
        self.state
            .order
            .iter()
            .position(|&id| id == self.state.index)
    }

    pub fn preview(&self, revision_hash: i32) -> [i32; 3] {
        match self.cursor() {
            None => [-1; 3],
            Some(pos) => targets(
                &self.state.order,
                pos,
                self.state.mode,
                !self.state.pending.is_empty(),
                revision_hash,
            ),
        }
    }

    fn reset_order(&mut self, first: i32) {
        let order = &mut self.state.order;
        for (id, entry) in order.iter_mut().enumerate() {
            *entry = id as i32;
        }
        if self.state.mode == SHUFFLE {
            for n in (2..=order.len()).rev() {
                order.swap(n - 1, self.random.below(n));
            }
            if let Some(pos) = order.iter().position(|&id| id == first) {
                order.swap(0, pos);
            }
        }
        self.place_pending();
    }

    fn place_pending(&mut self) {
        if self.state.pending.is_empty() {
            return;
        }
        let pending: HashSet<_> = self.state.pending.iter().copied().collect();
        self.state.order.retain(|id| !pending.contains(id));
        if let Some(pos) = self.cursor() {
            let at = pos + 1;
            self.state
                .order
                .splice(at..at, self.state.pending.iter().copied());
        }
    }

    pub fn cycle_mode(&mut self) {
        self.state.mode = (self.state.mode + 1) % 3;
        if self.state.mode != REPEAT_ONE {
            self.reset_order(self.state.index);
        }
    }

    /// An explicit selection keeps the existing mode. Shuffle-all draws the
    /// starting track and the permutation from the same Java random stream.
    pub(crate) fn replace(&mut self, size: usize, selected: Option<i32>) -> Result<(), QueueError> {
        if size == 0 || size > i32::MAX as usize {
            return Err(QueueError::Capacity);
        }
        if selected.is_some_and(|id| id as usize >= size) {
            return Err(QueueError::InvalidIndex);
        }
        self.state
            .order
            .try_reserve_exact(size.saturating_sub(self.state.order.len()))
            .map_err(|_| QueueError::Capacity)?;
        self.clear();
        self.state.order.resize(size, 0);
        self.state.index = match selected {
            Some(id) => id,
            None => {
                self.state.mode = SHUFFLE;
                self.random.below(size) as i32
            }
        };
        self.reset_order(self.state.index);
        Ok(())
    }

    /// Match only upcoming tracks, in playback order. Duplicate tracks before
    /// the cursor must not be moved out of history.
    pub fn insert_next(
        &mut self,
        mut same_media: impl FnMut(i32) -> bool,
    ) -> Result<Insertion, QueueError> {
        let pos = self.cursor().map_or(0, |n| n + 1);
        let upcoming = self.state.order[pos..]
            .iter()
            .position(|&id| same_media(id));
        let result = if let Some(offset) = upcoming {
            Insertion::Moved(self.state.order.remove(pos + offset))
        } else {
            if self.state.order.len() >= i32::MAX as usize {
                return Err(QueueError::Capacity);
            }
            let at = if pos == 0 { 0 } else { self.state.index + 1 };
            self.shift_indices(at, 1);
            Insertion::Created(at)
        };
        let id = match result {
            Insertion::Moved(id) | Insertion::Created(id) => id,
        };
        self.state.order.insert(pos, id);
        if pos > 0 {
            self.state.pending.retain(|&n| n != id);
            self.state.pending.insert(0, id);
        }
        Ok(result)
    }

    fn shift_indices(&mut self, at: i32, delta: i32) {
        let state = &mut self.state;
        for list in [&mut state.order, &mut state.history, &mut state.pending] {
            if delta < 0 {
                list.retain(|&id| id != at);
            }
            for id in list {
                if *id >= at {
                    *id += delta;
                }
            }
        }
    }

    /// True tells the host to stop playback and clear the saved position.
    pub fn remove(&mut self, id: i32) -> Result<bool, QueueError> {
        if id as usize >= self.state.order.len() {
            return Err(QueueError::InvalidIndex);
        }
        let pos = self.cursor().ok_or(QueueError::InvalidIndex)?;
        let current = id == self.state.index;
        self.shift_indices(id, -1);
        if current {
            let order = &self.state.order;
            self.state.index = if order.is_empty() {
                0
            } else {
                order[pos % order.len()]
            };
            self.state.pending.retain(|&n| n != self.state.index);
        } else if id < self.state.index {
            self.state.index -= 1;
        }
        Ok(current)
    }

    pub fn clear(&mut self) {
        self.state.index = 0;
        self.state.order.clear();
        self.state.pending.clear();
        self.state.history.clear();
    }

    fn activate(&mut self, id: i32) {
        self.state.index = id;
        self.state.pending.retain(|&n| n != id);
        self.place_pending();
    }

    pub fn select(&mut self, id: i32) -> Result<(), QueueError> {
        if id as usize >= self.state.order.len() {
            return Err(QueueError::InvalidIndex);
        }
        if id != self.state.index {
            self.state.history.push(self.state.index);
            let excess = self.state.history.len().saturating_sub(256);
            self.state.history.drain(..excess);
        }
        self.activate(id);
        Ok(())
    }

    pub fn advance(&mut self, finished: bool, revision_hash: i32) -> Option<i32> {
        let [pos, manual, natural] = self.preview(revision_hash);
        let next = if finished { natural } else { manual };
        if next < 0 {
            return None;
        }
        let wrap =
            self.state.mode == SHUFFLE && pos > 0 && pos as usize + 1 == self.state.order.len();
        self.select(next).ok()?;
        if wrap {
            self.reset_order(next);
        }
        Some(next)
    }

    pub fn previous(&mut self) -> Option<i32> {
        let pos = self.cursor()?;
        let state = &mut self.state;
        let prev_pos = if pos == 0 {
            state.order.len() - 1
        } else {
            pos - 1
        };
        let previous = state.history.pop().unwrap_or(state.order[prev_pos]);
        if state.mode == SHUFFLE
            && previous != state.index
            && (pos == 0 || state.order[prev_pos] != previous)
        {
            let from = state.order.iter().position(|&id| id == previous)?;
            state.order.remove(from);
            let to = if from < pos { pos - 1 } else { pos };
            state.order.insert(to, previous);
        }
        self.activate(previous);
        Some(previous)
    }
}
