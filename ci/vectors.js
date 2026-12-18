#!/usr/bin/env node
'use strict';

/**
 * Generates deterministic cryptographic test vectors from the CURRENT web/index.html JS
 * for byte-for-byte comparison in Kotlin Robolectric tests (KwVectorsTest.kt).
 *
 * Output: app/src/test/resources/vectors.json (or path passed as argv[2])
 */

const fs = require('fs');
const path = require('path');
const vm = require('vm');
const crypto = require('crypto');
const { webcrypto } = crypto;

const ROOT = path.resolve(__dirname, '..');
const INDEX_HTML = path.join(ROOT, 'web', 'index.html');
const OUT_PATH = process.argv[2]
  ? path.resolve(process.argv[2])
  : path.join(ROOT, 'app', 'src', 'test', 'resources', 'vectors.json');

const html = fs.readFileSync(INDEX_HTML, 'utf8');

// Extract all <script> blocks in order
const scripts = [];
const scriptRe = /<script([^>]*)>([\s\S]*?)<\/script>/g;
let m;
while ((m = scriptRe.exec(html)) !== null) {
  scripts.push({ attr: m[1].trim(), code: m[2] });
}

// Build a minimal browser-like VM context backed by Node's WebCrypto
let overrideGetRandomValues = null;
const sandbox = {
  console,
  Buffer,
  Uint8Array, Int8Array, Uint16Array, Int16Array, Uint32Array, Int32Array,
  BigUint64Array, BigInt64Array, Float32Array, Float64Array, ArrayBuffer, DataView,
  TextEncoder, TextDecoder,
  atob: (s) => Buffer.from(String(s), 'base64').toString('binary'),
  btoa: (s) => Buffer.from(String(s), 'binary').toString('base64'),
  crypto: {
    getRandomValues: (arr) => (overrideGetRandomValues ? overrideGetRandomValues(arr) : webcrypto.getRandomValues(arr)),
    subtle: webcrypto.subtle,
  },
  setTimeout, clearTimeout, setInterval, clearInterval,
  performance: { now: () => Date.now() },
  navigator: { userAgent: 'node-vectors' },
  location: { href: 'https://appassets.androidplatform.net/index.html', hash: '', protocol: 'https:' },
  document: {
    readyState: 'complete',
    documentElement: { setAttribute() {}, classList: { add() {}, remove() {}, toggle() {} }, style: { setProperty() {} } },
    body: { getAttribute() { return 'light'; }, setAttribute() {}, classList: { add() {}, remove() {}, toggle() {} }, appendChild() {} },
    addEventListener() {},
    getElementById() { return null; },
    querySelector() { return null; },
    querySelectorAll() { return []; },
    createElement() { return { style: {}, classList: { add() {}, remove() {}, toggle() {} }, setAttribute() {}, appendChild() {}, querySelector() { return null; }, querySelectorAll() { return []; } }; },
  },
  localStorage: (() => {
    const map = new Map();
    return {
      getItem: (k) => (map.has(k) ? map.get(k) : null),
      setItem: (k, v) => map.set(k, String(v)),
      removeItem: (k) => map.delete(k),
      clear: () => map.clear(),
      key: (i) => Array.from(map.keys())[i] || null,
      get length() { return map.size; },
    };
  })(),
  sessionStorage: { getItem() { return null; }, setItem() {}, removeItem() {} },
  addEventListener() {},
  requestAnimationFrame: (fn) => setTimeout(fn, 0),
};
sandbox.window = sandbox;
sandbox.self = sandbox;
sandbox.globalThis = sandbox;
const ctx = vm.createContext(sandbox);

function runScript(idx, label) {
  vm.runInContext(scripts[idx].code, ctx, { filename: `index.html#script-${idx}-${label}` });
}

// Load pure crypto / chain / library blocks from web/index.html:
// [9]=KwArgon2, [13]=ethers, [14]=solanaWeb3, [15]=bitcoinjs, [16]=KwUR, [17]=TonLib,
// [18]=FastCore, [19]=sjcl, [20]=crypto_utils, [21]=bip39_utils, [22]=xmr_utils,
// [25]=XmrUtils, [27]=XmrMnemonic, [49]=KwSend+KwChains, [51]=KwVend17, [52]=KwD17
for (const [idx, label] of [
  [9, 'KwArgon2'],
  [13, 'ethers'],
  [14, 'solana'],
  [15, 'bitcoinjs'],
  [16, 'KwUR'],
  [17, 'TonLib'],
  [18, 'FastCore'],
  [19, 'sjcl'],
  [20, 'crypto_utils'],
  [21, 'bip39_utils'],
  [22, 'xmr_utils'],
  [25, 'XmrUtils'],
  [27, 'XmrMnemonic'],
  [49, 'KwChains'],
  [51, 'KwVend17'],
  [52, 'KwD17'],
]) {
  runScript(idx, label);
}

// Extract KwPasskey IIFE from script [53] (lines around var KwPasskey = (function () { ... })();)
const s53 = scripts[53].code;
const pkStart = s53.indexOf('var KwPasskey = (function () {');
const pkEnd = s53.indexOf('try { window.KwPasskey = KwPasskey; } catch (e) {}') + 'try { window.KwPasskey = KwPasskey; } catch (e) {}'.length;
if (pkStart < 0 || pkEnd <= pkStart) throw new Error('Could not locate KwPasskey in web/index.html');
vm.runInContext(s53.slice(pkStart, pkEnd), ctx, { filename: 'index.html#KwPasskey' });

// Also extract btcLib..btcSignBip322 helpers from script [53]
const btcStart = s53.indexOf('function btcLib(');
const btcEnd = s53.indexOf('function btcPsbtParse(');
if (btcStart < 0 || btcEnd <= btcStart) throw new Error('Could not locate btcLib/btcSignEcdsa/btcSignBip322');
const btcChunk = s53.slice(btcStart, btcEnd);
vm.runInContext(`
  function u8b64(u){ return Buffer.from(u).toString('base64'); }
  function bhex(u){ return Buffer.from(u).toString('hex'); }
  function hexB(h){ return new Uint8Array(Buffer.from(String(h).replace(/^0x/,''), 'hex')); }
  function b64u(s){ return new Uint8Array(Buffer.from(String(s), 'base64')); }
  ${btcChunk}
  window.__btcSignEcdsa = btcSignEcdsa;
  window.__btcSignBip322 = btcSignBip322;
`, ctx, { filename: 'index.html#btcMsgSign' });

// Also extract Polyseed decode from script [24]
const s24 = scripts[24].code;
const polyStart = s24.indexOf('const POLY_EPOCH');
const polyEnd = s24.indexOf('/* =====', polyStart + 100);
if (polyStart >= 0 && polyEnd > polyStart) {
  try {
    vm.runInContext(s24.slice(polyStart, polyEnd) + '\nwindow.__polyDecodePhrase = polyDecodePhrase;\nwindow.__polyEncode = typeof polyEncode === "function" ? polyEncode : null;', ctx, { filename: 'index.html#polyseed' });
  } catch (e) {
    // ignore if polyseed references DOM helpers; we'll test it cleanly below
  }
}

const { ethers, FastCore, KwChains, KwD17, KwPasskey, XmrUtils, XmrMnemonic, KwArgon2, TonLib, KwUR } = sandbox;

const MNEMONIC = 'abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about';
const PASSPHRASES = ['', 'TREZOR'];
const FIXED_MSG = 'Kwallet deterministic test message v1';
const FIXED_MSG_BYTES = new TextEncoder().encode(FIXED_MSG);
const FIXED_MSG_HEX = Buffer.from(FIXED_MSG_BYTES).toString('hex');
const FIXED_MSG_B64 = Buffer.from(FIXED_MSG_BYTES).toString('base64');

const DEFAULT_PATH = {
  eth: "m/44'/60'/0'/0/{i}",
  sol: "m/44'/501'/{i}'/0'",
  btc: "m/84'/0'/0'/0/{i}",
  btc86: "m/86'/0'/0'/0/{i}",
  btc49: "m/49'/0'/0'/0/{i}",
  btc44: "m/44'/0'/0'/0/{i}",
  trx: "m/44'/195'/0'/0/{i}",
  sui: "m/44'/784'/{i}'/0'/0'",
  xrp: "m/44'/144'/0'/0/{i}",
  ada: "m/1852'/1815'/0'/0/{i}",
  near: "m/44'/397'/{i}'",
  icp: "m/44'/223'/0'/0/{i}",
  ton: "m/44'/607'/{i}'",
};

function hex(u) {
  return Buffer.from(u).toString('hex');
}

function unhex(h) {
  return new Uint8Array(Buffer.from(String(h).replace(/^0x/, ''), 'hex'));
}

function deriveChainAccounts(seedHex, entropyHex, passphrase, net, tpl, count = 3) {
  const realNet = net.startsWith('btc') ? 'btc' : net;
  const c = FastCore.makeCtx({
    net: realNet,
    seedHex,
    pathTpl: tpl,
    adaEnt: realNet === 'ada' ? entropyHex : null,
    pass: passphrase,
  });
  const out = [];
  for (let i = 0; i < count; i++) {
    const d = FastCore.derive(c, i, true);
    const entry = {
      index: i,
      path: tpl.replace(/\{i\}/g, String(i)),
      address: d.address,
      privateKey: d.privateKey || null,
      publicKey: null,
    };
    if (realNet === 'eth' || realNet === 'trx' || realNet === 'xrp' || realNet === 'icp') {
      const pkHex = d.privateKey.replace(/^0x/, '');
      entry.publicKey = ethers.SigningKey.computePublicKey('0x' + pkHex, true).slice(2);
      entry.publicKeyUncompressed = ethers.SigningKey.computePublicKey('0x' + pkHex, false).slice(2);
      if (realNet === 'icp') {
        entry.accountId = d.acct;
      }
    } else if (realNet === 'btc') {
      // WIF -> 32-byte priv -> compressed pubkey
      const raw = KwChains.util.b58dec(d.privateKey);
      const priv = raw.slice(1, 33);
      entry.privateKeyHex = hex(priv);
      entry.publicKey = ethers.SigningKey.computePublicKey('0x' + hex(priv), true).slice(2);
    } else if (realNet === 'sol') {
      const sk = KwChains.util.b58dec(d.privateKey);
      entry.publicKey = hex(sk.slice(32, 64));
    } else if (realNet === 'sui') {
      const dec = KwChains.util.bech32Dec(d.privateKey);
      // convert 5-bit words to bytes
      let acc = 0, bits = 0; const bytes = [];
      for (const v of dec.data) { acc = (acc << 5) | v; bits += 5; while (bits >= 8) { bits -= 8; bytes.push((acc >> bits) & 255); } }
      const seed32 = new Uint8Array(bytes.slice(1, 33));
      entry.publicKey = hex(KwChains.util.edPub(seed32));
    } else if (realNet === 'near') {
      const sk = KwChains.util.b58dec(d.privateKey.replace(/^ed25519:/, ''));
      entry.publicKey = 'ed25519:' + KwChains.util.b58enc(sk.slice(32, 64));
      entry.publicKeyHex = hex(sk.slice(32, 64));
    } else if (realNet === 'ada') {
      entry.publicKey = KwD17.adaPubHex(d.privateKey);
      const cStake = FastCore.makeCtx({ net: 'ada', seedHex, pathTpl: "m/1852'/1815'/0'/2/0", adaEnt: entropyHex, pass: passphrase });
      const dStake = FastCore.derive(cStake, 0, true);
      entry.stakePrivateKey = dStake.privateKey;
      entry.stakePublicKey = KwD17.adaPubHex(dStake.privateKey);
    } else if (realNet === 'ton') {
      const seed32 = unhex(d.privateKey);
      const pub32 = KwChains.util.edPub(seed32);
      entry.publicKey = hex(pub32);
      entry.addressW5R1 = TonLib.WalletContractV5R1.create({ workchain: 0, publicKey: Buffer.from(pub32) }).address.toString({ bounceable: false, urlSafe: true });
      entry.addressV4R2 = TonLib.WalletContractV4.create({ workchain: 0, publicKey: Buffer.from(pub32) }).address.toString({ bounceable: false, urlSafe: true });
      entry.initW5R1 = KwChains.ton.init(d.privateKey, 'w5r1');
      entry.initV4R2 = KwChains.ton.init(d.privateKey, 'v4r2');
    }
    out.push(entry);
  }
  return out;
}

async function computeCase(passphrase) {
  const mn = ethers.Mnemonic.fromPhrase(MNEMONIC, passphrase);
  const seedHex = ethers.hexlify(mn.computeSeed()).slice(2);
  const entropyHex = mn.entropy.slice(2);

  // 1. All 11 chains (plus BTC 86/49/44) accounts 0..2
  const chains = {};
  for (const [key, tpl] of Object.entries(DEFAULT_PATH)) {
    chains[key] = deriveChainAccounts(seedHex, entropyHex, passphrase, key, tpl, 3);
  }

  // Monero BIP39 (Cake m/44'/128'/0'/0/0 -> primary + subaddresses 0..2)
  const xmrSsk = await XmrUtils.get_ssk(seedHex, 0);
  const xmrAcc = FastCore.xmrAccount(xmrSsk);
  chains.xmr = [0, 1, 2].map((i) => {
    const p = XmrUtils.xmr_getpubs(xmrSsk, i, 0);
    return {
      index: i,
      major: 0,
      minor: i,
      address: p.address,
      spendKey: p.spendKey,
      viewKey: p.viewKey,
      pubSpend: hex(xmrAcc.encB),
      pubView: hex(xmrAcc.encV),
    };
  });

  // 2. Fixed message & fixed transaction signatures for EVERY chain (account 0)
  const signatures = {};

  // --- ETH / EVM ---
  {
    const acc0 = chains.eth[0];
    const acc1 = chains.eth[1];
    const w = new ethers.Wallet(acc0.privateKey.startsWith('0x') ? acc0.privateKey : '0x' + acc0.privateKey);
    const personalSig = await w.signMessage(FIXED_MSG);
    const typedDomain = {
      name: 'KwalletTest',
      version: '1',
      chainId: 1,
      verifyingContract: '0xCcCCccccCCCCcCCCCCCcCcCccCcCCCcCcccccccC',
    };
    const typedTypes = {
      Mail: [
        { name: 'from', type: 'address' },
        { name: 'to', type: 'address' },
        { name: 'contents', type: 'string' },
      ],
    };
    const typedValue = { from: acc0.address, to: acc1.address, contents: FIXED_MSG };
    const typedSig = await w.signTypedData(typedDomain, typedTypes, typedValue);

    const txEip1559 = {
      type: 2,
      chainId: 1,
      nonce: 7,
      to: acc1.address,
      value: '100000000000000000',
      gasLimit: '21000',
      maxFeePerGas: '30000000000',
      maxPriorityFeePerGas: '2000000000',
      data: '0x',
    };
    const signedEip1559 = await w.signTransaction(txEip1559);
    const txLegacy = {
      type: 0,
      chainId: 56,
      nonce: 3,
      to: acc1.address,
      value: '50000000000000000',
      gasLimit: '21000',
      gasPrice: '5000000000',
      data: '0x',
    };
    const signedLegacy = await w.signTransaction(txLegacy);
    signatures.eth = {
      message: { text: FIXED_MSG, signature: personalSig },
      typedData: { domain: typedDomain, types: typedTypes, value: typedValue, signature: typedSig },
      txEip1559: { input: txEip1559, signedHex: signedEip1559, hash: ethers.keccak256(signedEip1559) },
      txLegacy: { input: txLegacy, signedHex: signedLegacy, hash: ethers.keccak256(signedLegacy) },
    };
  }

  // --- SOL ---
  {
    const acc0 = chains.sol[0];
    const acc1 = chains.sol[1];
    const skBytes = KwChains.util.b58dec(acc0.privateKey);
    const msgSig = KwChains.util.edSign(skBytes.slice(0, 32), FIXED_MSG_BYTES);
    const blockhash = KwChains.util.b58enc(new Uint8Array(32).fill(5));
    const solReq = {
      chain: 'sol',
      kind: 'transfer',
      token: 'native',
      from: acc0.address,
      to: acc1.address,
      amount: '150000000',
      sol: { blockhash, cuLimit: 200000 },
      fee: { level: 'medium', levels: { medium: { cuPrice: '10000' } } },
    };
    const solBuilt = KwChains.sol.build(solReq, 'medium', acc0.privateKey);
    signatures.sol = {
      message: { text: FIXED_MSG, signatureHex: hex(msgSig.sig), signatureB58: KwChains.util.b58enc(msgSig.sig) },
      tx: {
        input: { from: acc0.address, to: acc1.address, amount: '150000000', blockhash, cuLimit: 200000, cuPrice: '10000' },
        rawBase64: solBuilt.raw,
        txHash: solBuilt.hash,
      },
    };
  }

  // --- BTC ---
  {
    const acc0 = chains.btc[0];
    const acc1 = chains.btc[1];
    const ecdsaMsg = sandbox.__btcSignEcdsa(acc0.privateKey, FIXED_MSG_BYTES);
    const bip322Msg = sandbox.__btcSignBip322(acc0.privateKey, FIXED_MSG_BYTES, acc0.address);
    const btcReq = {
      chain: 'btc',
      kind: 'transfer',
      token: 'native',
      from: acc0.address,
      to: acc1.address,
      amount: '50000',
      btc: {
        utxos: [
          {
            txid: '0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef',
            vout: 0,
            value: '100000',
          },
        ],
      },
      fee: { level: 'medium', levels: { medium: { rate: 10 } } },
    };
    const btcBuilt = KwChains.btc.build(btcReq, 'medium', acc0.privateKey);
    signatures.btc = {
      messageEcdsa: { text: FIXED_MSG, signature: ecdsaMsg.signature, messageHash: ecdsaMsg.messageHash },
      messageBip322: { text: FIXED_MSG, signature: bip322Msg.signature, messageHash: bip322Msg.messageHash },
      tx: {
        input: {
          from: acc0.address,
          to: acc1.address,
          amount: '50000',
          rate: 10,
          utxos: btcReq.btc.utxos,
        },
        rawHex: btcBuilt.raw,
        txHash: btcBuilt.hash,
        fee: String(btcBuilt.fee),
      },
    };
  }

  // --- TRX ---
  {
    const acc0 = chains.trx[0];
    const acc1 = chains.trx[1];
    const prefix = new TextEncoder().encode('\x19TRON Signed Message:\n' + FIXED_MSG_BYTES.length);
    const tipBuf = new Uint8Array(prefix.length + FIXED_MSG_BYTES.length);
    tipBuf.set(prefix, 0);
    tipBuf.set(FIXED_MSG_BYTES, prefix.length);
    const tipHash = ethers.keccak256(tipBuf);
    const tipSigObj = new ethers.SigningKey('0x' + acc0.privateKey.replace(/^0x/, '')).sign(tipHash);
    const tipSig = tipSigObj.r.slice(2) + tipSigObj.s.slice(2) + (tipSigObj.v === 27 ? '1b' : '1c');

    const refBlock = {
      number: 55000000,
      hash: '0000000003473bc000112233445566778899aabbccddeeff0011223344556677',
      ts: 1700000000000,
    };
    const trxReq = {
      chain: 'trx',
      kind: 'transfer',
      token: 'native',
      from: acc0.address,
      to: acc1.address,
      amount: '2500000',
      trx: {
        refBlock,
        estFee: '0',
      },
      fee: { level: 'medium', levels: { medium: {} } },
    };
    const trxBuilt = KwChains.trx.build(trxReq, 'medium', acc0.privateKey);
    signatures.trx = {
      message: { text: FIXED_MSG, signatureHex: tipSig },
      tx: {
        input: {
          from: acc0.address,
          to: acc1.address,
          amount: '2500000',
          refBlock,
        },
        rawHex: trxBuilt.raw,
        rawDataHex: trxBuilt.rawData,
        sigHex: trxBuilt.sig,
        txHash: trxBuilt.hash,
      },
    };
  }

  // --- SUI ---
  {
    const acc0 = chains.sui[0];
    const acc1 = chains.sui[1];
    const msgRes = KwD17.suiSignMsg(acc0.privateKey, FIXED_MSG_B64, acc0.address);
    const suiReq = {
      chain: 'sui',
      kind: 'transfer',
      token: 'native',
      from: acc0.address,
      to: acc1.address,
      amount: '500000000',
      sui: {
        gasBudget: '5000000',
        gasCoins: [
          {
            objectId: '0x1111111111111111111111111111111111111111111111111111111111111111',
            version: '42',
            digest: KwChains.util.b58enc(new Uint8Array(32).fill(7)),
          },
        ],
      },
      fee: { level: 'medium', levels: { medium: { gasPrice: '1000' } } },
    };
    const suiBuilt = KwChains.sui.build(suiReq, 'medium', acc0.privateKey);
    signatures.sui = {
      message: { text: FIXED_MSG, msgBase64: FIXED_MSG_B64, signature: msgRes.signature },
      tx: {
        input: {
          from: acc0.address,
          to: acc1.address,
          amount: '500000000',
          gasPrice: '1000',
          gasBudget: '5000000',
          gasCoins: suiReq.sui.gasCoins,
        },
        rawBase64: suiBuilt.raw,
        sigBase64: suiBuilt.sig,
        txHash: suiBuilt.hash,
      },
    };
  }

  // --- XRP ---
  {
    const acc0 = chains.xrp[0];
    const acc1 = chains.xrp[1];
    const msgRes = KwD17.xrpSignMsg(acc0.privateKey, FIXED_MSG_HEX, acc0.address);
    const xrpReq = {
      chain: 'xrp',
      kind: 'transfer',
      token: 'native',
      from: acc0.address,
      to: acc1.address,
      amount: '1500000',
      xrp: { sequence: 10, lastLedger: 85000000, destinationTag: 12345 },
      fee: { level: 'medium', levels: { medium: { drops: '12' } } },
    };
    const xrpBuilt = KwChains.xrp.build(xrpReq, 'medium', acc0.privateKey);
    signatures.xrp = {
      message: { text: FIXED_MSG, msgHex: FIXED_MSG_HEX, signedMessage: msgRes.signedMessage, publicKey: msgRes.publicKey },
      tx: {
        input: {
          from: acc0.address,
          to: acc1.address,
          amount: '1500000',
          drops: '12',
          sequence: 10,
          lastLedger: 85000000,
          destTag: 12345,
        },
        rawHex: xrpBuilt.raw,
        txHash: xrpBuilt.hash,
      },
    };
  }

  // --- ADA ---
  {
    const acc0 = chains.ada[0];
    const acc1 = chains.ada[1];
    const msgRes = KwD17.adaSignData(acc0.privateKey, acc0.address, FIXED_MSG_HEX, acc0.address, { stake: acc0.stakePrivateKey });
    const adaReq = {
      chain: 'ada',
      kind: 'transfer',
      token: 'native',
      from: acc0.address,
      to: acc1.address,
      amount: '2000000',
      ada: {
        ttl: 120000000,
        params: {
          minFeeA: 44,
          minFeeB: 155381,
          coinsPerUtxoByte: 4310,
        },
        utxos: [
          {
            txHash: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
            index: 0,
            lovelace: '5000000',
            assets: [],
          },
        ],
      },
      fee: { level: 'medium', levels: { medium: {} } },
    };
    const adaBuilt = KwChains.ada.build(adaReq, 'medium', acc0.privateKey);
    signatures.ada = {
      message: { text: FIXED_MSG, payloadHex: FIXED_MSG_HEX, signature: msgRes.signature, key: msgRes.key },
      tx: {
        input: {
          from: acc0.address,
          to: acc1.address,
          amount: '2000000',
          ttl: 120000000,
          feeA: 44,
          feeB: 155381,
          coinsPerByte: 4310,
          utxos: adaReq.ada.utxos,
        },
        rawHex: adaBuilt.raw,
        txHash: adaBuilt.hash,
        fee: String(adaBuilt.fee),
      },
    };
  }

  // --- NEAR ---
  {
    const acc0 = chains.near[0];
    const acc1 = chains.near[1];
    const nepNonce = new Uint8Array(32).fill(0x2a);
    const recipient = 'example.near';
    const borshStr = (s) => {
      const b = new TextEncoder().encode(s);
      const o = new Uint8Array(4 + b.length);
      o[0] = b.length & 255; o[1] = (b.length >> 8) & 255; o[2] = (b.length >> 16) & 255; o[3] = (b.length >>> 24) & 255;
      o.set(b, 4);
      return o;
    };
    const tag = 2147484061 >>> 0;
    const tagB = new Uint8Array([tag & 255, (tag >> 8) & 255, (tag >> 16) & 255, (tag >>> 24) & 255]);
    const payload = Buffer.concat([tagB, borshStr(FIXED_MSG), nepNonce, borshStr(recipient), Buffer.from([0])]);
    const nepHash = unhex(ethers.sha256(payload).slice(2));
    const sk = KwChains.util.b58dec(acc0.privateKey.replace(/^ed25519:/, ''));
    const nepSig = KwChains.util.edSign(sk.slice(0, 32), nepHash);

    const nearReq = {
      chain: 'near',
      kind: 'transfer',
      token: 'native',
      from: acc0.address,
      to: acc1.address,
      amount: '1000000000000000000000000',
      balance: { token: '5000000000000000000000000', gas: '5000000000000000000000000' },
      near: {
        nonce: '12',
        blockHash: KwChains.util.b58enc(new Uint8Array(32).fill(9)),
      },
      fee: { level: 'medium', levels: { medium: {} } },
    };
    const nearBuilt = KwChains.near.build(nearReq, 'medium', acc0.privateKey);
    signatures.near = {
      message: {
        text: FIXED_MSG,
        recipient,
        nonceHex: hex(nepNonce),
        signatureHex: hex(nepSig.sig),
        signatureB64: Buffer.from(nepSig.sig).toString('base64'),
      },
      tx: {
        input: {
          from: acc0.address,
          to: acc1.address,
          amount: '1000000000000000000000000',
          nonce: '12',
          blockHash: nearReq.near.blockHash,
        },
        rawBase64: nearBuilt.raw,
        txHash: nearBuilt.hash,
      },
    };
  }

  // --- ICP ---
  {
    const acc0 = chains.icp[0];
    const acc1 = chains.icp[1];
    const icpDigest = ethers.sha256(FIXED_MSG_BYTES);
    const icpSigObj = new ethers.SigningKey('0x' + acc0.privateKey.replace(/^0x/, '')).sign(icpDigest);
    const icpMsgSig = icpSigObj.r.slice(2) + icpSigObj.s.slice(2);

    const fixedNowMs = 1700000000000;
    const fixedIcpNonce = Uint8Array.from([1, 2, 3, 4, 5, 6, 7, 8]);
    const icpReq = {
      chain: 'icp',
      kind: 'transfer',
      token: 'native',
      from: acc0.address,
      to: acc1.address,
      amount: '100000000',
      balance: { token: '500000000', gas: '500000000' },
      icp: {
        canister: 'ryjl3-tyaaa-aaaaa-aaaba-cai',
        fee: '10000',
        nowMs: fixedNowMs,
      },
      fee: { level: 'medium', levels: { medium: { e8s: '10000' } } },
    };
    overrideGetRandomValues = (arr) => {
      for (let i = 0; i < arr.length; i++) arr[i] = fixedIcpNonce[i % fixedIcpNonce.length];
      return arr;
    };
    const icpBuilt = KwChains.icp.build(icpReq, 'medium', acc0.privateKey);
    overrideGetRandomValues = null;
    signatures.icp = {
      message: { text: FIXED_MSG, signatureHex: icpMsgSig },
      tx: {
        input: {
          from: acc0.address,
          to: acc1.address,
          amount: '100000000',
          canister: 'ryjl3-tyaaa-aaaaa-aaaba-cai',
          fee: '10000',
          nowMs: fixedNowMs,
          nonceHex: hex(fixedIcpNonce),
        },
        rawCborHex: icpBuilt.raw,
        txHash: icpBuilt.hash,
      },
    };
  }

  // --- TON ---
  {
    const acc0 = chains.ton[0];
    const acc1 = chains.ton[1];
    const tonProofRes = KwChains.ton.proof(
      acc0.privateKey,
      { domain: 'example.org', timestamp: 1700000000, payload: FIXED_MSG },
      acc0.address,
      'w5'
    );
    const tonStateInit = KwChains.ton.init(acc0.publicKey, 'w5');
    const tonSignDataRes = KwChains.ton.signData(
      acc0.privateKey,
      { type: 'text', text: FIXED_MSG, domain: 'example.org', timestamp: 1700000000 },
      acc0.address,
      'w5'
    );
    const tonReq = {
      chain: 'ton',
      kind: 'transfer',
      token: 'native',
      from: acc0.address,
      to: acc1.address,
      amount: '500000000',
      balance: { token: '5000000000', gas: '5000000000' },
      ton: {
        version: 'w5',
        seqno: 5,
        deployed: true,
        validUntil: 1700000300,
        memo: 'kwallet',
        fee: '10000000',
      },
      fee: { level: 'medium', levels: { medium: {} } },
    };
    const tonBuilt = KwChains.ton.build(tonReq, 'medium', acc0.privateKey);
    signatures.ton = {
      proof: {
        input: { domain: 'example.org', timestamp: 1700000000, payload: FIXED_MSG, ver: 'w5' },
        signature: tonProofRes.signature,
        address: tonProofRes.address,
        stateInit: tonStateInit,
      },
      signData: {
        input: { type: 'text', text: FIXED_MSG, domain: 'example.org', timestamp: 1700000000, ver: 'w5' },
        signature: tonSignDataRes.signature,
        address: tonSignDataRes.address,
      },
      tx: {
        input: {
          from: acc0.address,
          to: acc1.address,
          amount: '500000000',
          version: 'w5',
          seqno: 5,
          deployed: true,
          validUntil: 1700000300,
          memo: 'kwallet',
        },
        rawBase64: tonBuilt.raw,
        txHash: tonBuilt.hash,
      },
    };
  }

  // --- XMR ---
  {
    const x0 = chains.xmr[0];
    const msgHash = ethers.keccak256(FIXED_MSG_BYTES).slice(2);
    signatures.xmr = {
      primaryAddress: x0.address,
      subaddress1: chains.xmr[1].address,
      subaddress2: chains.xmr[2].address,
      spendKey: x0.spendKey,
      viewKey: x0.viewKey,
      pubSpend: x0.pubSpend,
      pubView: x0.pubView,
      keccakMsgHex: msgHash,
    };
  }

  // 3. Passkeys for 3 sites (v1, v2, v3) using ICP account 0 private key
  const icpPriv0 = chains.icp[0].privateKey;
  const icpAddr0 = chains.icp[0].address;
  const passkeySites = ['id.ai', 'github.com', 'example.com'];
  const fixedChallenge = new Uint8Array(32);
  for (let i = 0; i < 32; i++) fixedChallenge[i] = (i * 7 + 3) & 255;
  const fixedPrfSalt = new Uint8Array(32);
  for (let i = 0; i < 32; i++) fixedPrfSalt[i] = (i * 11 + 5) & 255;

  const passkeys = {};
  for (const rp of passkeySites) {
    const origin = 'https://' + rp;
    const rpHash = KwPasskey._t.sha(new TextEncoder().encode(rp));
    const authData = new Uint8Array(37);
    authData.set(rpHash, 0);
    authData[32] = 0x1d;
    const cdh = KwPasskey._t.sha(new TextEncoder().encode(JSON.stringify({ type: 'webauthn.get', challenge: KwPasskey.b64u(fixedChallenge), origin })));

    // v1 (1-based slot index 1)
    const v1Ids = KwPasskey.ids(icpPriv0, rp, 3);
    const v1Make = KwPasskey.make({ key: icpPriv0, rpId: rp, idx: 1, challenge: fixedChallenge, origin });
    const v1Assert = KwPasskey.assert({ key: icpPriv0, rpId: rp, idx: 1, challenge: fixedChallenge, origin });
    const v1MakeH = KwPasskey.makeH({ key: icpPriv0, rpId: rp, idx: 1, uv: true });
    const v1Prf = KwPasskey.prfH(icpPriv0, rp, 1, [fixedPrfSalt]);

    // v2 (slot 1)
    const v2SlotCred = KwPasskey.v2.slotId(icpAddr0, rp, 1);
    const v2SlotW = { t: 'slot', n: 1 };
    const v2Make = KwPasskey.v2.make({ key: icpPriv0, rpId: rp, w: v2SlotW, cred: v2SlotCred, uv: true });
    const v2Assert = KwPasskey.v2.assert({ key: icpPriv0, rpId: rp, w: v2SlotW, cred: v2SlotCred, authData, cdh });
    const v2Prf = KwPasskey.v2.prf(icpPriv0, rp, v2SlotW, [fixedPrfSalt]);

    // v3 (slot 1)
    const v3Cred = KwPasskey.v3.slotId(icpPriv0, rp, 1);
    const v3W = { t: 'slot', n: 1 };
    const v3Make = KwPasskey.v3.make({ key: icpPriv0, rpId: rp, w: v3W, cred: v3Cred, uv: true });
    const v3Assert = KwPasskey.v3.assert({ key: icpPriv0, rpId: rp, w: v3W, cred: v3Cred, authData, cdh });
    const v3Prf = KwPasskey.v3.prf(icpPriv0, rp, v3W, [fixedPrfSalt]);

    passkeys[rp] = {
      origin,
      challengeHex: hex(fixedChallenge),
      prfSaltHex: hex(fixedPrfSalt),
      authDataHex: hex(authData),
      cdhHex: hex(cdh),
      v1: {
        ids: v1Ids,
        coseHex: KwPasskey.coseOf(icpPriv0, rp, 1),
        make: {
          id: v1Make.credId,
          attObj: v1Make.attObj,
          clientData: v1Make.clientData,
        },
        makeH: {
          credId: v1MakeH.credId,
          publicKey: v1MakeH.publicKey,
          attestationObject: v1MakeH.attestationObject,
        },
        assert: {
          id: v1Assert.credId,
          authData: v1Assert.authData,
          sig: v1Assert.sig,
          clientData: v1Assert.clientData,
        },
        prfFirstB64: v1Prf[0],
      },
      v2: {
        slotCredB64: KwPasskey.b64u(v2SlotCred),
        make: {
          credId: v2Make.credId,
          publicKey: v2Make.publicKey,
          attestationObject: v2Make.attestationObject,
        },
        assert: {
          credId: v2Assert.credId,
          sig: v2Assert.sig,
        },
        prfFirstB64: v2Prf[0],
      },
      v3: {
        credB64: KwPasskey.b64u(v3Cred),
        make: {
          credId: v3Make.credId,
          publicKey: v3Make.publicKey,
          attestationObject: v3Make.attestationObject,
        },
        assert: {
          credId: v3Assert.credId,
          sig: v3Assert.sig,
        },
        prfFirstB64: v3Prf[0],
      },
    };
  }

  // 4. TextAuth engine vault key derivation (KwPasskey.vault) + deterministic KwEngineCore ops
  const vault = KwPasskey.vault(icpPriv0);
  const masterBytes = Buffer.from(vault.vaultMaster, 'base64url');
  const saltBytes = Buffer.from('TextAuth v1', 'utf8');
  const hkdfTa = (ikm, info, len = 32) => Buffer.from(crypto.hkdfSync('sha256', ikm, saltBytes, Buffer.from(info, 'utf8'), len));

  const taDeriveInfo = 'kwauth/pw/example.com';
  const taDeriveOut = hkdfTa(masterBytes, taDeriveInfo, 32);
  const taMacInfo = 'kwauth/sitetag';
  const taMacKey = hkdfTa(masterBytes, taMacInfo, 32);
  const taMacOut = crypto.createHmac('sha256', taMacKey).update(FIXED_MSG_BYTES).digest();

  const fixedIv = Buffer.from('00112233445566778899aabb', 'hex');
  const recKind = 1, recId = '0102030405060708', recVer = '42', recDeleted = false;
  const recPlain = Buffer.from('{"title":"Note 1","body":"Secret"}', 'utf8');
  const recKey = hkdfTa(masterBytes, `kwauth/${recKind}/${recId}`, 32);
  const recAad = Buffer.from(`kwauth/rec/${recKind}/${recId}/${recVer}/${recDeleted ? 1 : 0}`, 'utf8');
  const c1 = crypto.createCipheriv('aes-256-gcm', recKey, fixedIv);
  c1.setAAD(recAad);
  const recCt = Buffer.concat([Buffer.from([2]), fixedIv, c1.update(recPlain), c1.final(), c1.getAuthTag()]);

  const partId = 'aabbccdd11223344', partIdx = 0;
  const partPlain = Buffer.from('chunk-0-payload-bytes', 'utf8');
  const partKey = hkdfTa(masterBytes, `kwauth/4/${partId}`, 32);
  const partAad = Buffer.from(`kwauth/chunk/${partId}/${partIdx}`, 'utf8');
  const c2 = crypto.createCipheriv('aes-256-gcm', partKey, fixedIv);
  c2.setAAD(partAad);
  const partCt = Buffer.concat([fixedIv, c2.update(partPlain), c2.final(), c2.getAuthTag()]);

  const keyedInfo = 'kwauth/outbox';
  const keyedKey = hkdfTa(masterBytes, keyedInfo, 32);
  const keyedAad = Buffer.from('aad-keyed', 'utf8');
  const c3 = crypto.createCipheriv('aes-256-gcm', keyedKey, fixedIv);
  c3.setAAD(keyedAad);
  const keyedCt = Buffer.concat([fixedIv, c3.update(recPlain), c3.final(), c3.getAuthTag()]);

  const textAuth = {
    icpPrivHex: icpPriv0,
    vault,
    derive: { info: taDeriveInfo, outHex: taDeriveOut.toString('hex') },
    mac: { info: taMacInfo, dataHex: FIXED_MSG_HEX, outHex: taMacOut.toString('hex') },
    sealRec: {
      kind: recKind,
      idHex: recId,
      ver: recVer,
      deleted: recDeleted,
      ivHex: fixedIv.toString('hex'),
      plainHex: recPlain.toString('hex'),
      cipherHex: recCt.toString('hex'),
    },
    sealPart: {
      idHex: partId,
      index: partIdx,
      ivHex: fixedIv.toString('hex'),
      plainHex: partPlain.toString('hex'),
      cipherHex: partCt.toString('hex'),
    },
    sealKeyed: {
      info: keyedInfo,
      ivHex: fixedIv.toString('hex'),
      aadHex: keyedAad.toString('hex'),
      plainHex: recPlain.toString('hex'),
      cipherHex: keyedCt.toString('hex'),
    },
  };

  return {
    mnemonic: MNEMONIC,
    passphrase,
    seedHex,
    entropyHex,
    chains,
    signatures,
    passkeys,
    textAuth,
  };
}

(async () => {
  const cases = [];
  for (const pp of PASSPHRASES) {
    cases.push(await computeCase(pp));
  }

  // Extra deterministic checks: Monero 25-word seed + KwArgon2 + KwUR encode/decode
  const xmr25 = 'sequence atlas unveil summon pebbles tuesday beer rudely snake rockets different fuselage woven tagged bested dented vegan hover rapid fawns obvious muppet randomly seasons randomly';
  const xmr25Ssk = XmrMnemonic.toSpendKeyHex(xmr25);
  const xmr25Acc = FastCore.xmrAccount(xmr25Ssk);
  const xmr25Addr0 = FastCore.xmrAddr(xmr25Acc, 0, 0);
  const xmr25Addr1 = FastCore.xmrAddr(xmr25Acc, 0, 1);

  // Small Argon2id test vector (fast in tests, matches RFC 9106 & KwArgon2)
  const a2Salt = new Uint8Array([1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16]);
  const a2Out = KwArgon2.hash({ pass: new TextEncoder().encode('123456'), salt: a2Salt, t: 2, m: 256, p: 1, len: 32 });

  const out = {
    generatedBy: 'ci/vectors.js',
    appVersion: '3.99.59',
    cases,
    xmr25: {
      mnemonic: xmr25,
      spendKey: xmr25Ssk,
      viewKey: xmr25Acc.viewKey,
      address0: xmr25Addr0,
      address1: xmr25Addr1,
    },
    argon2id: {
      password: '123456',
      saltHex: hex(a2Salt),
      t: 2,
      m: 256,
      p: 1,
      dkLen: 32,
      outHex: hex(a2Out),
    },
  };

  fs.mkdirSync(path.dirname(OUT_PATH), { recursive: true });
  fs.writeFileSync(OUT_PATH, JSON.stringify(out, null, 2) + '\n', 'utf8');
  console.log(`Wrote vectors to ${OUT_PATH} (${cases.length} cases, ${fs.statSync(OUT_PATH).size} bytes)`);
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
