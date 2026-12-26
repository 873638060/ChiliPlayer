use player_core::reorder;

const SEED: i64 = -44_042_142_424_244;
const ROUND: [i32; 12] = [1, 1, 7, 0, 0, 3, 4, 0, 6, 2, 5, 1];

#[test]
fn enter_shuffle_pins_current_then_reinserts_pending() {
    let input = [4, 0, 7, 2, 1, 0, 1, 2, 3, 4, 5, 6, 1, 6, 2];
    assert_eq!(
        reorder(9, -1, 7, 0, 0, &input).unwrap(),
        [4, 1, 7, 2, 1, 4, 1, 6, 0, 3, 2, 5, 1, 6, 2]
    );
    assert_eq!(reorder(9, 1, 0, 0, SEED, &[0; 5]).unwrap(), [0, 1, 0, 0, 0]);
}

#[test]
fn wrap_uses_old_revision_for_selection_and_seed_for_permutation() {
    for op in [10, 11] {
        let wrapped = reorder(op, 99, 7, -203410981, SEED, &ROUND).unwrap();
        assert_eq!(wrapped, [0, 1, 7, 0, 1, 0, 6, 5, 4, 1, 2, 3, 1]);
        let different_seed = reorder(op, 99, 7, -203410981, 0, &ROUND).unwrap();
        assert_eq!(different_seed, [0, 1, 7, 0, 1, 0, 1, 3, 2, 6, 4, 5, 1]);
        assert_eq!(reorder(op, 0, 7, 0, SEED, &ROUND).unwrap()[0], 3);
    }
    let mut full = ROUND.to_vec();
    full[4] = 256;
    full.extend((0..256).map(|id| id % 7));
    let wrapped = reorder(10, 0, 7, 0, SEED, &full).unwrap();
    assert_eq!(wrapped[4], 256);
    assert_eq!(&wrapped[12..267], &full[13..]);
    assert_eq!(wrapped.last(), Some(&1));
}

#[test]
fn replace_and_shuffle_all_consume_different_random_draws() {
    let mut old = [1, 2, 3, 1, 2, 0, 1, 2, 2, 0, 1];
    for mode in [0, 2] {
        old[1] = mode;
        assert_eq!(
            reorder(12, 1, 2, 0, SEED, &old).unwrap(),
            [1, mode, 2, 0, 0, 0, 1]
        );
    }
    assert_eq!(
        reorder(13, i32::MIN, 7, 0, SEED, &old).unwrap(),
        [3, 1, 7, 0, 0, 3, 2, 5, 0, 6, 1, 4]
    );
    old[1] = 1;
    assert_eq!(
        reorder(12, 4, 7, 0, SEED, &old).unwrap(),
        [4, 1, 7, 0, 0, 4, 6, 5, 0, 1, 2, 3]
    );
    assert_eq!(
        reorder(13, 42, 1, 0, 0, &[0; 5]).unwrap(),
        [0, 1, 1, 0, 0, 0]
    );
}

#[test]
fn reject_wrong_mode_size_position_pending_and_selection() {
    assert!(reorder(8, 0, 7, 0, 0, &ROUND).is_none());
    assert!(reorder(9, 0, 7, 0, 0, &ROUND).is_none());
    assert!(reorder(9, 0, 1, 0, 0, &[0; 5]).is_none());
    for op in [10, 11] {
        assert!(reorder(op, 0, 6, 0, 0, &ROUND).is_none());
        assert!(reorder(op, 0, 1, 0, 0, &[0, 1, 1, 0, 0, 0]).is_none());
        assert!(reorder(op, 0, 2, 0, 0, &[1, 0, 2, 0, 0, 0, 1]).is_none());
        assert!(reorder(op, 0, 2, 0, 0, &[0, 1, 2, 0, 0, 0, 1]).is_none());
        assert!(reorder(op, 0, 2, 0, 0, &[1, 1, 2, 1, 0, 0, 1, 0]).is_none());
    }
    for op in [12, 13] {
        assert!(reorder(op, 0, 5, 0, 0, &[0, 1, 2, 0, 0, 1, 1]).is_none());
        assert!(reorder(op, 0, 8192, 0, 0, &ROUND).is_some());
        for size in [i32::MIN, -1, 0, 8193, i32::MAX] {
            assert!(reorder(op, 0, size, 0, 0, &ROUND).is_none());
        }
    }
    assert!(reorder(12, -1, 3, 0, 0, &ROUND).is_none());
    assert!(reorder(12, 3, 3, 0, 0, &ROUND).is_none());
}
