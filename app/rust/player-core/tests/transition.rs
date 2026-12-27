use player_core::transition;

#[test]
fn replay_keeps_pending_and_history_across_source_renumbering() {
    let initial = [1, 0, 4, 0, 1, 0, 1, 2, 3, 0];
    let mut words = transition(0, 0, 0, &initial).unwrap();
    assert_eq!(words, initial);
    let steps: &[(i32, i32, &[i32])] = &[
        (5, 3, &[1, 0, 4, 1, 1, 0, 1, 3, 2, 3, 0]),
        (5, -1, &[1, 0, 5, 2, 1, 0, 1, 2, 4, 3, 2, 4, 0]),
        (6, 0, &[0, 0, 4, 2, 0, 0, 1, 3, 2, 1, 3]),
        (3, 0, &[1, 0, 4, 1, 1, 0, 1, 3, 2, 3, 0]),
        (4, 0, &[0, 0, 4, 1, 0, 0, 3, 1, 2, 3]),
        (1, 3, &[3, 0, 4, 0, 1, 0, 3, 1, 2, 0]),
        (6, 3, &[1, 0, 3, 0, 1, 0, 1, 2, 0]),
        (7, 0, &[0, 0, 0, 0, 0]),
        (5, -1, &[0, 0, 1, 0, 0, 0]),
    ];
    for &(op, arg, expected) in steps {
        words = transition(op, arg, i32::MIN, &words).unwrap();
        assert_eq!(words, expected);
    }
}

#[test]
fn replay_distinguishes_repeat_one_and_host_randomness() {
    let shuffle = [0, 1, 3, 0, 0, 2, 0, 1];
    let repeat = transition(8, 0, 0, &shuffle).unwrap();
    assert_eq!(repeat, [0, 2, 3, 0, 0, 2, 0, 1]);
    assert_eq!(transition(3, 0, 0, &repeat).unwrap(), repeat);
    let manual = transition(2, 0, 0, &repeat).unwrap();
    assert_eq!(manual, [1, 2, 3, 0, 1, 2, 0, 1, 0]);
    let normal = transition(8, 0, 0, &manual).unwrap();
    assert_eq!(normal, [1, 0, 3, 0, 1, 0, 1, 2, 0]);
    assert!(transition(8, 0, 0, &normal).is_none());
    for op in [2, 3] {
        assert!(transition(op, 0, 0, &[1, 1, 2, 0, 0, 0, 1]).is_none());
        assert!(transition(op, 0, 0, &[0, 1, 1, 0, 0, 0]).is_some());
    }
}

#[test]
fn live_state_rejects_corrupt_lengths_and_legacy_repairs() {
    let malformed: &[&[i32]] = &[
        &[],
        &[0, 0, 0, 0],
        &[1, 0, 0, 0, 0],
        &[-1, 0, 1, 0, 0, 0],
        &[0, 3, 1, 0, 0, 0],
        &[0, 0, -1, 0, 0],
        &[0, 0, i32::MAX, i32::MAX, i32::MAX],
        &[0, 0, 1, -1, 0],
        &[0, 0, 1, 0, -1],
        &[0, 0, 1, 0, 0],
        &[0, 0, 1, 0, 0, 0, 0],
        &[0, 0, 2, 0, 0, 0, 0],
        &[0, 0, 2, 0, 0, 2, 1],
        &[0, 0, 2, 1, 0, 0, 1, 0],
        &[0, 0, 3, 2, 0, 0, 1, 2, 1, 1],
        &[0, 0, 2, 1, 0, 0, 1, 2],
        &[0, 0, 2, 0, 1, 0, 1, -1],
    ];
    for words in malformed {
        assert!(transition(0, 0, 0, words).is_none(), "{words:?}");
    }
    let valid = [1, 0, 3, 0, 0, 0, 1, 2];
    for (op, arg) in [(9, 0), (1, 3), (6, -1), (5, -2), (5, 0), (5, 1), (5, 3)] {
        assert!(transition(op, arg, 0, &valid).is_none());
    }
    for op in [1, 2, 3, 4, 6] {
        assert!(transition(op, 0, 0, &[0; 5]).is_none());
    }
}

#[test]
fn replay_enforces_track_and_history_limits() {
    let mut words = vec![0, 0, 8192, 0, 256];
    words.extend(0..8192);
    words.extend(0..256);
    assert!(transition(5, -1, 0, &words).is_none());
    assert!(transition(5, 8191, 0, &words).is_some());
    let next = transition(2, 0, 0, &words).unwrap();
    assert_eq!(next.len(), words.len());
    assert_eq!(next[5 + 8192], 1);
    assert_eq!(next.last(), Some(&0));
    words[4] = 257;
    words.push(256);
    assert!(transition(0, 0, 0, &words).is_none());
    let mut large = vec![0, 0, 8193, 0, 0];
    large.extend(0..8193);
    assert!(transition(0, 0, 0, &large).is_none());
}
