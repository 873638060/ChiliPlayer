//! One deterministic command on a bounded, self-contained live queue.
//! The host owns media-key matching, new shuffle seeds and all persistence.
use super::{Queue, Snapshot, SHUFFLE};

const MAX_TRACKS: usize = 8192;
const MAX_HISTORY: usize = 256;
pub const MAX_TRANSITION_WORDS: usize = 5 + 2 * MAX_TRACKS + MAX_HISTORY;

fn restore(words: &[i32], seed: i64) -> Option<Queue> {
    let &[index, mode, size, next, past, ref lists @ ..] = words else {
        return None;
    };
    let (size, next, past) = (size as usize, next as usize, past as usize);
    // Check each count before adding them, including on 32-bit hosts.
    if size > MAX_TRACKS
        || next > size.saturating_sub(1)
        || past > MAX_HISTORY
        || lists.len() != size + next + past
    {
        return None;
    }
    let (order, rest) = lists.split_at(size);
    let (pending, history) = rest.split_at(next);
    let input = Snapshot {
        index,
        mode,
        order: order.to_vec(),
        pending: pending.to_vec(),
        history: history.to_vec(),
    };
    // Queue::restore repairs old on-disk data. A live diagnostic must reject
    // every such repair: never compare against a different starting state.
    let queue = Queue::restore(size, input, seed).ok()?;
    let state = queue.snapshot();
    (state.index == index
        && state.mode == mode
        && state.order == order
        && state.pending == pending
        && state.history == history)
        .then_some(queue)
}

fn pack(state: &Snapshot) -> Option<Vec<i32>> {
    let size = state.order.len();
    let next = state.pending.len();
    let past = state.history.len();
    let mut words = Vec::new();
    words.try_reserve_exact(5 + size + next + past).ok()?;
    words.extend([
        state.index,
        state.mode,
        size as i32,
        next as i32,
        past as i32,
    ]);
    words.extend_from_slice(&state.order);
    words.extend_from_slice(&state.pending);
    words.extend_from_slice(&state.history);
    Some(words)
}

/// Protocol 2, in both directions: index, mode, three lengths, then the
/// source indices of play order, explicit next items and playback history.
/// Invalid snapshots and steps requiring host randomness return None.
pub fn transition(op: i32, arg: i32, revision_hash: i32, before: &[i32]) -> Option<Vec<i32>> {
    let mut queue = restore(before, 0)?;
    let state = queue.snapshot();
    match op {
        0 => {} // Restore only.
        1 => queue.select(arg).ok()?,
        2 | 3 => {
            if state.mode == SHUFFLE
                && state.order.len() > 1
                && state.order.last() == Some(&state.index)
            {
                return None; // The next round would need Java's shuffle RNG.
            }
            queue.advance(op == 3, revision_hash)?;
        }
        4 => {
            queue.previous()?;
        }
        5 => {
            if arg == -1 {
                if state.order.len() == MAX_TRACKS {
                    return None;
                }
            } else {
                let cursor = state.order.iter().position(|&id| id == state.index)?;
                if !state.order[cursor + 1..].contains(&arg) {
                    return None;
                }
            }
            queue.insert_next(|id| id == arg).ok()?;
        }
        6 => {
            queue.remove(arg).ok()?;
        }
        7 => queue.clear(),
        8 if state.mode != 0 => queue.cycle_mode(),
        _ => return None,
    }
    pack(queue.snapshot())
}

/// Protocol 3 reuses the protocol 2 snapshot and supplies a fresh shuffle
/// seed. The previous revision hash still selects the first song at a wrap.
pub fn reorder(
    op: i32,
    arg: i32,
    new_size: i32,
    revision_hash: i32,
    seed: i64,
    before: &[i32],
) -> Option<Vec<i32>> {
    let size = new_size as usize;
    if size > MAX_TRACKS {
        return None;
    }
    let mut queue = restore(before, seed)?;
    let state = queue.snapshot();
    match op {
        9 if state.mode == 0 && size == state.order.len() => queue.cycle_mode(),
        10 | 11
            if state.mode == SHUFFLE
                && size == state.order.len()
                && size >= 2
                && state.order.last() == Some(&state.index)
                && state.pending.is_empty() =>
        {
            queue.advance(op == 11, revision_hash)?;
        }
        12 | 13 => queue.replace(size, (op == 12).then_some(arg)).ok()?,
        _ => return None,
    }
    pack(queue.snapshot())
}
