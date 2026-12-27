use player_core::completion_action;

// Wire values are fixed independently of the implementation.
const ACTIVE_REMOTE: i32 = 1 | 2 | 32;
const ACTIVE_LOCAL: i32 = ACTIVE_REMOTE | 8;

#[test]
fn playback_flags_gate_both_completion_and_late_probe_results() {
    for flags in 0..64 {
        for availability in -1..=1 {
            let expected = match flags {
                ACTIVE_REMOTE => 1,
                ACTIVE_LOCAL => [2, 3, 1][(availability + 1) as usize],
                _ => 0,
            };
            assert_eq!(
                completion_action(flags, 120_000, 288_000, availability),
                expected,
                "flags={flags}, availability={availability}"
            );
        }
    }
}

#[test]
fn local_end_requires_more_than_five_seconds_remaining() {
    for (position, duration) in [(0, 5_001), (14_999, 20_000), (i32::MAX - 5_001, i32::MAX)] {
        assert_eq!(completion_action(ACTIVE_LOCAL, position, duration, -1), 2);
        assert_eq!(completion_action(ACTIVE_LOCAL, position, duration, 0), 3);
        assert_eq!(completion_action(ACTIVE_LOCAL, position, duration, 1), 1);
    }
}

#[test]
fn ordinary_and_unknown_endpoints_never_probe_or_preserve() {
    for (position, duration) in [
        (0, 5_000),
        (15_000, 20_000),
        (20_001, 20_000),
        (-1, 20_000),
        (0, 0),
        (i32::MIN, i32::MAX),
        (i32::MAX, i32::MIN),
        (i32::MAX - 5_000, i32::MAX),
    ] {
        for availability in -1..=1 {
            assert_eq!(
                completion_action(ACTIVE_LOCAL, position, duration, availability),
                1
            );
        }
    }
}

#[test]
fn invalid_wire_values_are_rejected_even_if_playback_would_be_ignored() {
    for flags in [64, ACTIVE_LOCAL | 64, -1, i32::MIN, i32::MAX] {
        assert_eq!(completion_action(flags, 0, 10_000, -1), -1);
    }
    for availability in [-2, 2, i32::MIN, i32::MAX] {
        for flags in [0, ACTIVE_LOCAL, ACTIVE_REMOTE] {
            assert_eq!(completion_action(flags, 0, 10_000, availability), -1);
        }
    }
}
