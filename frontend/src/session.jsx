import { createContext, useContext } from 'react';

// The signed-in user from GET /me: { username, roles: ['EMPLOYEE', 'MANAGER'] }. App loads it once.
const Session = createContext(null);

export const SessionProvider = Session.Provider;

export function useSession() {
  const me = useContext(Session);
  return {
    me,
    isManager: !!me?.roles.includes('MANAGER'),
    isEmployee: !!me?.roles.includes('EMPLOYEE'),
  };
}
