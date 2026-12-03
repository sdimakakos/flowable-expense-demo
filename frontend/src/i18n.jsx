import { createContext, useContext, useEffect, useMemo } from 'react';
import { useStoredState } from './useStoredState';

// ---------------------------------------------------------------------------
// Translations. The backend only sends codes (expense types, statuses, roles);
// every label the user sees comes from here.
// To add a language: add a block with the same keys and an entry in `languages`.
// Missing keys fall back to English, then to the code.
// To add an expense type: add the enum constant in ExpenseType.java (+ migration) and a label under expenseType.
// The Form builder and Process modeller pages are in English only.
// ---------------------------------------------------------------------------
export const languages = { en: 'English', el: 'Ελληνικά' };

const translations = {
  en: {
    title: 'Expense Approval',
    loading: 'Loading…',
    submitTitle: 'Submit an expense',
    type: 'Type',
    chooseType: 'Choose a type…',
    amount: 'Amount',
    description: 'Description',
    submit: 'Submit',
    submitHint: 'Amounts up to 100 are auto-approved; above 100 go to a manager.',
    managerTasks: 'Manager tasks',
    noTasks: 'No open tasks.',
    employee: 'Employee',
    approve: 'Approve',
    openForm: 'Open form',
    closeForm: 'Close form',
    allExpenses: 'All expenses',
    myExpenses: 'My expenses',
    nothingYet: 'Nothing submitted yet.',
    status: 'Status',
    submitted: 'Submitted',
    decidedBy: 'Decided by',
    auto: 'automatic',
    notAllowed: 'Not allowed for your role',
    requestFailed: 'Request failed',
    managersOnly: 'Only managers can open this page.',
    nav: {
      expenses: 'Expenses',
      formBuilder: 'Form builder',
      processModeller: 'Process modeller',
      pin: 'Keep menu open',
      unpin: 'Collapse menu',
      logout: 'Log out',
      signedInAs: 'Signed in as',
      language: 'Language',
    },
    roles: { EMPLOYEE: 'Employee', MANAGER: 'Manager' },
    expenseType: {
      TRAVEL: 'Travel',
      MEALS: 'Meals',
      ACCOMMODATION: 'Accommodation',
      EQUIPMENT: 'Equipment',
      OTHER: 'Other',
    },
    expenseStatus: {
      SUBMITTED: 'Waiting for manager',
      APPROVED: 'Approved',
      REJECTED: 'Rejected',
    },
  },
  el: {
    title: 'Έγκριση εξόδων',
    loading: 'Φόρτωση…',
    submitTitle: 'Υποβολή εξόδου',
    type: 'Τύπος',
    chooseType: 'Επιλέξτε τύπο…',
    amount: 'Ποσό',
    description: 'Περιγραφή',
    submit: 'Υποβολή',
    submitHint: 'Ποσά έως 100 εγκρίνονται αυτόματα· πάνω από 100 πηγαίνουν σε διευθυντή.',
    managerTasks: 'Εργασίες διευθυντή',
    noTasks: 'Δεν υπάρχουν ανοιχτές εργασίες.',
    employee: 'Υπάλληλος',
    approve: 'Έγκριση',
    openForm: 'Άνοιγμα φόρμας',
    closeForm: 'Κλείσιμο φόρμας',
    allExpenses: 'Όλα τα έξοδα',
    myExpenses: 'Τα έξοδά μου',
    nothingYet: 'Δεν έχει υποβληθεί τίποτα ακόμη.',
    status: 'Κατάσταση',
    submitted: 'Υποβλήθηκε',
    decidedBy: 'Απόφαση από',
    auto: 'αυτόματα',
    notAllowed: 'Δεν επιτρέπεται για τον ρόλο σας',
    requestFailed: 'Το αίτημα απέτυχε',
    managersOnly: 'Μόνο οι διευθυντές έχουν πρόσβαση σε αυτή τη σελίδα.',
    nav: {
      expenses: 'Έξοδα',
      formBuilder: 'Σχεδίαση φορμών',
      processModeller: 'Σχεδίαση διαδικασιών',
      pin: 'Μόνιμα ανοιχτό μενού',
      unpin: 'Σύμπτυξη μενού',
      logout: 'Αποσύνδεση',
      signedInAs: 'Συνδεδεμένος ως',
      language: 'Γλώσσα',
    },
    roles: { EMPLOYEE: 'Υπάλληλος', MANAGER: 'Διευθυντής' },
    expenseType: {
      TRAVEL: 'Ταξίδι',
      MEALS: 'Γεύματα',
      ACCOMMODATION: 'Διαμονή',
      EQUIPMENT: 'Εξοπλισμός',
      OTHER: 'Άλλο',
    },
    expenseStatus: {
      SUBMITTED: 'Αναμένει διευθυντή',
      APPROVED: 'Εγκρίθηκε',
      REJECTED: 'Απορρίφθηκε',
    },
    // Form.io forms: keyed by the English text in the form design (labels, option labels, messages).
    // A label added in the builder shows in English until it is added here.
    formio: {
      'Employee': 'Υπάλληλος',
      'Expense type': 'Τύπος',
      'Amount': 'Ποσό',
      'Decision': 'Απόφαση',
      'Approve': 'Έγκριση',
      'Reject': 'Απόρριψη',
      'Comment': 'Σχόλιο',
      'Complete review': 'Ολοκλήρωση ελέγχου',
      'Travel': 'Ταξίδι',
      'Meals': 'Γεύματα',
      'Accommodation': 'Διαμονή',
      'Equipment': 'Εξοπλισμός',
      'Other': 'Άλλο',
      'Please give a reason for rejecting': 'Δώστε αιτιολογία για την απόρριψη',
      required: '{{field}}: υποχρεωτικό πεδίο',
      error: 'Διορθώστε τα παρακάτω σφάλματα πριν την υποβολή.',
      complete: 'Η υποβολή ολοκληρώθηκε',
    },
  },
};

// Form.io wants { el: {...}, en: {...} }
export const formioI18n = Object.fromEntries(Object.entries(translations).map(([code, d]) => [code, d.formio || {}]));

// t('submit'), t('expenseType.TRAVEL'): current language -> English -> the key's last part (the code)
function makeT(lang) {
  const lookup = (dict, key) => key.split('.').reduce((o, k) => (o == null ? undefined : o[k]), dict);
  return key => lookup(translations[lang], key) ?? lookup(translations.en, key) ?? key.split('.').pop();
}

function browserLanguage() {
  const browser = (navigator.language || 'en').slice(0, 2);
  return languages[browser] ? browser : 'en';
}

const I18n = createContext({ lang: 'en', setLang: () => {}, t: makeT('en') });

/** The chosen language, remembered in this browser (the side menu changes it). */
export function LanguageProvider({ children }) {
  const [stored, setLang] = useStoredState('lang', browserLanguage);
  const lang = languages[stored] ? stored : 'en';
  useEffect(() => { document.documentElement.lang = lang; }, [lang]);
  const value = useMemo(() => ({ lang, setLang, t: makeT(lang) }), [lang, setLang]);
  return <I18n.Provider value={value}>{children}</I18n.Provider>;
}

export const useI18n = () => useContext(I18n);

export function formatAmount(value, lang) {
  return new Intl.NumberFormat(lang, { minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(value);
}

export function formatDate(value, lang) {
  return value ? new Date(value).toLocaleString(lang) : '';
}
