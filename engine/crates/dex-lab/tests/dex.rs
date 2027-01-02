use capdroid_dex_lab::{Dex, Error, interpret_int};

#[test]
fn executes_register_program() {
    // const/16 v0, 42; return v0
    assert_eq!(interpret_int(&[0x0013, 42, 0x000f], 1, &[], 10), Ok(42));
    // add-int v0, v1, v2; return v0. Arguments occupy the highest registers.
    assert_eq!(
        interpret_int(&[0x0090, 0x0201, 0x000f], 3, &[20, 22], 10),
        Ok(42)
    );
}

#[test]
fn interpreter_rejects_invalid_programs() {
    assert_eq!(
        interpret_int(&[0x000f], 1, &[], 10),
        Err(Error::Invalid("uninitialized register"))
    );
    assert_eq!(
        interpret_int(&[0x0013], 1, &[], 10),
        Err(Error::Invalid("truncated instruction"))
    );
    assert_eq!(
        interpret_int(&[0x000e], 1, &[], 10),
        Err(Error::Unsupported("opcode", 0x0e))
    );
    assert_eq!(
        interpret_int(&[0x0000, 0xff28], 0, &[], 10),
        Err(Error::BudgetExceeded)
    );
    // goto +1 into an instruction operand, not a legal instruction start.
    assert_eq!(
        interpret_int(&[0x0228, 0x0013, 42, 0x000f], 1, &[], 10),
        Err(Error::Invalid("branch target"))
    );
}

#[test]
fn rejects_malformed_dex_without_panicking() {
    for size in 0..128 {
        assert!(Dex::parse(&vec![0; size]).is_err());
    }
}

#[test]
#[ignore = "run verify.sh to compile and test an actual DEX fixture"]
fn real_dex_fixture() {
    let path = std::env::var("CAPDROID_DEX_FIXTURE").expect("CAPDROID_DEX_FIXTURE must be set");
    let bytes = std::fs::read(path).unwrap();
    let dex = Dex::parse(&bytes).unwrap();
    assert_eq!(dex.run_static_int("LProbe;", "answer", &[], 100), Ok(42));
    assert_eq!(
        dex.run_static_int("LProbe;", "compute", &[18, 9], 100),
        Ok(74)
    );
    assert_eq!(dex.run_static_int("LProbe;", "choose", &[-17], 100), Ok(17));
    assert_eq!(dex.run_static_int("LProbe;", "choose", &[17], 100), Ok(22));
    assert_eq!(
        dex.run_static_int("LProbe;", "divide", &[i32::MIN, -1], 100),
        Ok(i32::MIN)
    );
    assert_eq!(
        dex.run_static_int("LProbe;", "divide", &[7, 0], 100),
        Err(Error::DivisionByZero)
    );
    assert!(
        dex.run_static_int("LProbe;", "notSupported", &[1], 100)
            .is_err()
    );
    assert!(
        dex.run_static_int("LProbe;", "nonexistent", &[], 100)
            .is_err()
    );
    for n in 0..bytes.len() {
        assert!(Dex::parse(&bytes[..n]).is_err(), "truncation at {n}");
    }
}
