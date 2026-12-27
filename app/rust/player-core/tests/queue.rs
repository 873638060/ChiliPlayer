use player_core::{navigation, preview, revision_hash, Insertion, Queue, QueueError, Snapshot};

fn saved(index: i32, mode: i32, order: &[i32]) -> Snapshot {
    Snapshot {
        index,
        mode,
        order: order.to_vec(),
        pending: vec![],
        history: vec![],
    }
}

#[test]
fn strict_preview_checks_input_before_indexing() {
    assert_eq!(preview(0, 0, 1, false, 0, &[]), Ok([-1; 3]));
    assert_eq!(preview(1, 0, 1, false, -1, &[0]), Ok([0, 0, 0]));
    for order in [&[0, 0][..], &[-1, 1], &[0, 2], &[1]] {
        assert_eq!(
            preview(2, 0, 0, false, 0, order),
            Err(QueueError::InvalidOrder)
        );
    }
    assert_eq!(
        preview(1, 1, 0, false, 0, &[0]),
        Err(QueueError::InvalidIndex)
    );
    assert_eq!(
        preview(1, 0, 3, false, 0, &[0]),
        Err(QueueError::InvalidMode)
    );
    assert!(preview(usize::MAX, usize::MAX, 0, false, 0, &[]).is_err());
}

#[test]
fn navigation_prefers_source_history_and_wraps_in_play_order() {
    assert_eq!(navigation(0, 0, 2, false, 0, &[], -1), Ok([-1; 4]));
    for tail in [-1, 0] {
        assert_eq!(navigation(1, 0, 1, false, 0, &[0], tail), Ok([0; 4]));
    }
    let order = [2, 0, 3, 1];
    for mode in 0..=2 {
        for pending in [false, true] {
            for (cursor, &index) in order.iter().enumerate() {
                let expected = preview(4, index as usize, mode, pending, -37, &order).unwrap();
                for tail in -1..4 {
                    let result =
                        navigation(4, index as usize, mode, pending, -37, &order, tail).unwrap();
                    assert_eq!(result[..3], expected);
                    let previous = if tail == -1 {
                        order[(cursor + 3) % 4]
                    } else {
                        tail
                    };
                    assert_eq!(result[3], previous);
                }
            }
        }
    }
}

#[test]
fn navigation_rejects_bad_history_and_live_snapshots() {
    for tail in [i32::MIN, -2, 2, i32::MAX] {
        assert_eq!(
            navigation(2, 0, 1, false, 0, &[0, 1], tail),
            Err(QueueError::InvalidIndex)
        );
    }
    assert_eq!(
        navigation(0, 0, 0, false, 0, &[], 0),
        Err(QueueError::InvalidIndex)
    );
    assert_eq!(
        navigation(1, 1, 0, false, 0, &[0], -1),
        Err(QueueError::InvalidIndex)
    );
    assert_eq!(
        navigation(1, 0, 3, false, 0, &[0], -1),
        Err(QueueError::InvalidMode)
    );
    for order in [&[0, 0][..], &[-1, 1], &[0, 2], &[1]] {
        assert_eq!(
            navigation(2, 0, 0, false, 0, order, 1),
            Err(QueueError::InvalidOrder)
        );
    }
}

#[test]
fn repeat_one_yields_to_manual_next_and_explicit_next() {
    let order = [2, 0, 1];
    assert_eq!(preview(3, 0, 2, false, 0, &order), Ok([1, 1, 0]));
    assert_eq!(preview(3, 0, 2, true, 0, &order), Ok([1, 1, 1]));
    assert_eq!(preview(3, 1, 0, false, 0, &order), Ok([2, 2, 2]));
}

#[test]
fn boundary_seed_matches_java_utf16_and_signed_int() {
    let hash = revision_hash("note\u{1f3b5}");
    assert_eq!(hash, -1_037_923_733);
    let order: Vec<i32> = (0..2084).collect();
    assert_eq!(
        preview(2084, 2083, 1, false, hash, &order),
        Ok([2083, 66, 66])
    );
    let hash = revision_hash("abc");
    assert_eq!(hash, 96_354);
    assert_eq!(preview(9, 8, 1, false, hash, &order[..9]), Ok([8, 7, 7]));
}

#[test]
fn legacy_snapshot_rebuilds_order_but_keeps_pending_and_history() {
    let mut old = saved(1, 1, &[]);
    old.pending = vec![0, 2, -1, 0];
    old.history = vec![0, -1, 0, 2];
    let q = Queue::restore(2, old, 0).unwrap();
    assert_eq!(q.preview(0), [0, 0, 0]);
    assert_eq!(q.snapshot().pending, [0]);
    assert_eq!(q.snapshot().history, [0, 0]);
    let corrupt = saved(9, -1, &[1, 1]);
    let q = Queue::restore(2, corrupt, 0).unwrap();
    assert_eq!(q.snapshot(), &saved(1, 0, &[0, 1]));
}

#[test]
fn shuffle_reset_pins_current_and_preserves_injected_next() {
    let mut q = Queue::restore(7, saved(4, 1, &[]), 0).unwrap();
    assert_eq!(q.snapshot().order, [4, 0, 3, 2, 6, 1, 5]);
    assert_eq!(q.insert_next(|id| id == 5), Ok(Insertion::Moved(5)));
    q.cycle_mode();
    assert_eq!(q.advance(true, 0), Some(5));
    assert_eq!(q.advance(true, 0), Some(5));
    assert_eq!(q.advance(false, 0), Some(0));
    q.cycle_mode();
    assert_eq!(q.snapshot().order, [0, 1, 2, 3, 4, 5, 6]);
}

#[test]
fn restore_large_queue_and_move_without_duplication() {
    let mut q = Queue::restore(2085, saved(1941, 1, &[]), 73).unwrap();
    let chosen = q.snapshot().order[1500];
    assert_eq!(
        q.insert_next(|id| id == chosen),
        Ok(Insertion::Moved(chosen))
    );
    assert_eq!(q.preview(0), [0, chosen, chosen]);
    assert_eq!(q.remove(chosen), Ok(false));
    let s = q.snapshot();
    let expected = preview(2084, s.index as usize, 1, false, 0, &s.order).unwrap();
    let restored = Queue::restore(2084, s.clone(), 999).unwrap();
    assert_eq!(restored.preview(0), expected);
    assert_eq!(restored.snapshot(), s);
}

#[test]
fn previous_round_history_survives_restart() {
    let mut q = Queue::restore(7, saved(6, 1, &[0, 1, 2, 3, 4, 5, 6]), 1).unwrap();
    let hash = revision_hash("queue-xyz");
    let next = q.preview(hash)[1];
    assert_ne!(next, 6);
    assert_eq!(q.advance(true, hash), Some(next));
    assert_eq!(q.snapshot().order[0], next);
    let mut q = Queue::restore(7, q.snapshot().clone(), 13).unwrap();
    assert_eq!(q.previous(), Some(6));
    assert_eq!(q.advance(false, hash), Some(next));
}

#[test]
fn insert_duplicate_moves_first_future_match_only() {
    let mut q = Queue::restore(5, saved(1, 0, &[0, 1, 4, 3, 2]), 0).unwrap();
    assert_eq!(
        q.insert_next(|id| matches!(id, 0 | 2 | 3)),
        Ok(Insertion::Moved(3))
    );
    assert_eq!(q.snapshot().order, [0, 1, 3, 4, 2]);
    assert_eq!(q.insert_next(|id| id == 0), Ok(Insertion::Created(2)));
    assert_eq!(q.snapshot().order, [0, 1, 2, 4, 5, 3]);
    assert_eq!(q.snapshot().pending, [2, 4]);
    assert_eq!(q.remove(1), Ok(true));
    assert_eq!(q.snapshot().index, 1);
    assert_eq!(q.snapshot().pending, [3]);
}

#[test]
fn empty_queue_and_invalid_edits() {
    let mut q = Queue::restore(0, saved(0, 1, &[]), 0).unwrap();
    assert_eq!(q.advance(false, 0), None);
    assert_eq!(q.previous(), None);
    assert_eq!(q.remove(-1), Err(QueueError::InvalidIndex));
    assert_eq!(q.select(0), Err(QueueError::InvalidIndex));
    assert_eq!(q.insert_next(|_| false), Ok(Insertion::Created(0)));
    assert!(q.snapshot().pending.is_empty());
    assert_eq!(q.remove(0), Ok(true));
    assert_eq!(q.preview(0), [-1; 3]);
}

#[test]
fn history_is_bounded_and_tracks_source_renumbering() {
    let mut q = Queue::restore(2, saved(0, 0, &[]), 0).unwrap();
    for _ in 0..300 {
        let _ = q.advance(false, 0);
    }
    assert_eq!(q.snapshot().history.len(), 256);
    assert_eq!(q.insert_next(|_| false), Ok(Insertion::Created(1)));
    assert_eq!(q.previous(), Some(2));
    assert_eq!(q.remove(0), Ok(false));
    assert_eq!(q.snapshot().index, 1);
    assert!(q.snapshot().history.iter().all(|&id| id == 1));
    q.clear();
    assert_eq!(q.snapshot(), &saved(0, 0, &[]));
}

#[test]
fn mixed_commands_keep_preview_and_restart_consistent() {
    let mut q = Queue::restore(7, saved(0, 1, &[]), 37).unwrap();
    let mut input = 17u32;
    for step in 0..2000 {
        input = input.wrapping_mul(1664525).wrapping_add(1013904223);
        let size = q.snapshot().order.len();
        let candidate = (input as usize % size.max(1)) as i32;
        match input >> 29 {
            0 => q.cycle_mode(),
            1 if size > 0 => q.select(candidate).unwrap(),
            2 | 3 if size > 0 => {
                q.remove(candidate).unwrap();
            }
            4 => {
                let _ = q.previous();
            }
            5 | 6 => {
                let natural = input >> 29 == 5;
                let predicted = q.preview(step)[if natural { 2 } else { 1 }];
                assert_eq!(q.advance(natural, step).unwrap_or(-1), predicted);
            }
            _ => {
                q.insert_next(|id| id == candidate).unwrap();
            }
        }
        let s = q.snapshot();
        let expected = preview(
            s.order.len(),
            s.index as usize,
            s.mode,
            !s.pending.is_empty(),
            step,
            &s.order,
        )
        .unwrap();
        assert_eq!(q.preview(step), expected);
        let mut restored = Queue::restore(s.order.len(), s.clone(), 0).unwrap();
        assert_eq!(restored.snapshot(), s);
        let planned = navigation(
            s.order.len(),
            s.index as usize,
            s.mode,
            !s.pending.is_empty(),
            step,
            &s.order,
            s.history.last().copied().unwrap_or(-1),
        )
        .unwrap();
        assert_eq!(planned[..3], expected);
        assert_eq!(planned[3], restored.previous().unwrap_or(-1));
    }
}
