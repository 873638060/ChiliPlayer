//! Playback order uses zero-based indices into the original track list.
//! Only the cursor is a position in that order. Android owns the tracks.
#![forbid(unsafe_code)]

mod completion;
mod queue;
mod transition;
pub use completion::completion_action;
pub use queue::{Insertion, Queue, Snapshot};
pub use transition::{reorder, transition, MAX_TRANSITION_WORDS};

const SHUFFLE: i32 = 1;
const REPEAT_ONE: i32 = 2;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum QueueError {
    InvalidIndex,
    InvalidMode,
    InvalidOrder,
    Capacity,
}

/// Return [cursor, manual next, natural next]. An empty queue has no targets.
/// Keep the public boundary strict: never silently rebuild a corrupt live order.
pub fn preview(
    size: usize,
    index: usize,
    mode: i32,
    has_pending: bool,
    revision_hash: i32,
    order: &[i32],
) -> Result<[i32; 3], QueueError> {
    if !(0..=REPEAT_ONE).contains(&mode) {
        return Err(QueueError::InvalidMode);
    }
    validate_order(size, order)?;
    if size == 0 {
        return Ok([-1; 3]);
    }
    if index >= size {
        return Err(QueueError::InvalidIndex);
    }
    let cursor = order
        .iter()
        .position(|&id| id as usize == index)
        .ok_or(QueueError::InvalidIndex)?;
    Ok(targets(order, cursor, mode, has_pending, revision_hash))
}

/// Return [cursor, manual next, natural next, previous] from one live order.
/// History contains source indices, not cursor positions. Only -1 means absent.
pub fn navigation(
    size: usize,
    index: usize,
    mode: i32,
    has_pending: bool,
    revision_hash: i32,
    order: &[i32],
    history_tail: i32,
) -> Result<[i32; 4], QueueError> {
    let history = match history_tail {
        -1 => None,
        id if id >= 0 && (id as usize) < size => Some(id),
        _ => return Err(QueueError::InvalidIndex),
    };
    let [cursor, manual, natural] = preview(size, index, mode, has_pending, revision_hash, order)?;
    if size == 0 {
        return Ok([-1; 4]);
    }
    let previous = previous_target(order, cursor as usize, history);
    Ok([cursor, manual, natural, previous])
}

// Both a prediction and the actual transition must prefer even a repeated
// history entry over the preceding item in a nonempty, validated order.
fn previous_target(order: &[i32], cursor: usize, history: Option<i32>) -> i32 {
    history.unwrap_or_else(|| {
        order[if cursor == 0 {
            order.len() - 1
        } else {
            cursor - 1
        }]
    })
}

fn validate_order(size: usize, order: &[i32]) -> Result<(), QueueError> {
    if size != order.len() || size > i32::MAX as usize {
        return Err(QueueError::InvalidOrder);
    }
    let mut seen = Vec::new();
    seen.try_reserve_exact(size)
        .map_err(|_| QueueError::Capacity)?;
    seen.resize(size, false);
    for &id in order {
        let slot = seen.get_mut(id as usize).ok_or(QueueError::InvalidOrder)?;
        if *slot {
            return Err(QueueError::InvalidOrder);
        }
        *slot = true;
    }
    Ok(())
}

// Call only with a validated permutation and a cursor within it.
fn targets(
    order: &[i32],
    cursor: usize,
    mode: i32,
    has_pending: bool,
    revision_hash: i32,
) -> [i32; 3] {
    let next = if cursor + 1 < order.len() {
        order[cursor + 1]
    } else if mode == SHUFFLE && cursor > 0 {
        // Exclude the last item; Deck.nextIndex uses the revision as a stable seed.
        order[JavaRandom::new(i64::from(revision_hash)).below(cursor)]
    } else {
        order[0]
    };
    let natural = if mode == REPEAT_ONE && !has_pending {
        order[cursor]
    } else {
        next
    };
    [cursor as i32, next, natural]
}

/// Java String.hashCode iterates UTF-16 code units, including surrogate pairs.
pub fn revision_hash(revision: &str) -> i32 {
    revision
        .encode_utf16()
        .fold(0i32, |h, c| h.wrapping_mul(31).wrapping_add(i32::from(c)))
}

// java.util.Random.nextInt(bound), for Java-compatible shuffle replay.
struct JavaRandom(u64);

impl JavaRandom {
    const MULTIPLIER: u64 = 0x5deece66d;
    const MASK: u64 = (1 << 48) - 1;

    fn new(seed: i64) -> Self {
        Self((seed as u64 ^ Self::MULTIPLIER) & Self::MASK)
    }

    fn below(&mut self, bound: usize) -> usize {
        let bound = bound as u64;
        loop {
            self.0 = self.0.wrapping_mul(Self::MULTIPLIER).wrapping_add(11) & Self::MASK;
            let bits = self.0 >> 17;
            if bound.is_power_of_two() {
                return ((bound * bits) >> 31) as usize;
            }
            let value = bits % bound;
            // Java retries when the signed 32-bit sum overflows.
            if bits - value + bound - 1 <= i32::MAX as u64 {
                return value as usize;
            }
        }
    }
}
