Certificate chains for AttestationTest.
- <device>_<sdk>_*.pem and invalid_*.pem: real or altered test data from github.com/android/keyattestation (testdata/),
  Apache License 2.0, copyright Google LLC, commit a933713dc758d7f2d224fe78a9fa77b113bae587. They hold no serial numbers or IMEIs.
- made_up_*.pem: made with openssl for cases there are no real samples of. They chain to a root that nothing trusts.
